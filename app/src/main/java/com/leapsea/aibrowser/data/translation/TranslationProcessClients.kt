package com.leapsea.aibrowser.data.translation

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.RemoteException
import com.leapsea.aibrowser.core.AppLogger
import com.leapsea.aibrowser.domain.translation.TextTranslationEngine
import com.leapsea.aibrowser.domain.translation.PageLanguageIdentifier
import com.leapsea.aibrowser.domain.translation.TranslationModelManager
import com.leapsea.aibrowser.service.TranslationProcessService
import com.leapsea.aibrowser.translation.ITranslationProcessService
import com.leapsea.aibrowser.translation.ITranslationResultCallback
import com.leapsea.aibrowser.domain.translation.TranslationClientLifetime
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong

/**
 * :web 进程的惰性 AIDL 连接。构造对象不会 bind；第一条用户触发的模型或翻译调用才启动
 * :translation 进程。连接断开时所有排队和在途调用都会收到失败，避免页面永久卡在准备态。
 *
 * 资源边界：bind 超过 [BIND_TIMEOUT_MS] 视为失败；调用可声明超时；排队数量有上限；
 * 没有任何在途调用且没有打开的翻译引擎持续 [IDLE_UNBIND_MS] 后解绑，让约 30 MB 模型所在进程可被回收。
 */
class TranslationProcessConnector(context: Context) {
    private val appContext = context.applicationContext
    // Binder 回调统一切回主线程，让 Activity 层无需感知 IPC 线程模型。
    private val mainHandler = Handler(Looper.getMainLooper())
    // queued、activeCalls、service 和 binding 必须由同一把锁保护状态转换。
    private val lock = Any()
    private val nextCallId = AtomicLong(1L)
    private val queued = ArrayDeque<PendingCall>()
    // 仅保留失败结束函数，不跨进程保存页面文本。
    private val activeCalls = linkedMapOf<Long, PendingCall>()
    private var service: ITranslationProcessService? = null
    private var binding = false
    private var bound = false
    // 已发出 prepare 且未 close 的引擎持有者；远端 Translator 存活期间不能空闲解绑。
    private val openOwners = HashSet<TranslationClientLifetime>()
    // 以调用 ID 索引超时计时器，正常完成时可精确取消。
    private val callTimeouts = HashMap<Long, Runnable>()
    // bind 后服务迟迟不连接（进程启动失败等）时，让排队调用尽快失败而不是无限等待。
    private val bindTimeout = Runnable {
        val timedOut = synchronized(lock) { binding && service == null }
        if (timedOut) failAll(TimeoutException("TRANSLATION_PROCESS_BIND_TIMEOUT"), releaseBinding = true)
    }
    // 执行前在锁内再次确认空闲，期间若有新调用则放弃解绑。
    private val idleUnbind = Runnable {
        val shouldUnbind = synchronized(lock) {
            val idle = bound && queued.isEmpty() && activeCalls.isEmpty() && openOwners.isEmpty()
            if (idle) {
                service = null
                bound = false
            }
            idle
        }
        if (shouldUnbind) {
            AppLogger.info("Translation process idle; unbinding")
            runCatching { appContext.unbindService(connection) }
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val connected = binder?.let(ITranslationProcessService.Stub::asInterface)
            if (connected == null) {
                failAll(IllegalStateException("TRANSLATION_PROCESS_NULL_BINDER"), releaseBinding = true)
                return
            }
            mainHandler.removeCallbacks(bindTimeout)
            // 先原子地接管队列，再在锁外发起 IPC，避免同步 Binder 回调死锁。
            val calls = synchronized(lock) {
                service = connected
                binding = false
                bound = true
                buildList { while (queued.isNotEmpty()) add(queued.removeFirst()) }
            }
            calls.forEach { dispatch(connected, it) }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            // 断开后不隐式重放翻译，由上层决定是否再次触发。
            failAll(IllegalStateException("TRANSLATION_PROCESS_DISCONNECTED"), releaseBinding = true)
        }

        override fun onBindingDied(name: ComponentName?) {
            failAll(IllegalStateException("TRANSLATION_PROCESS_DIED"), releaseBinding = true)
        }

        override fun onNullBinding(name: ComponentName?) {
            failAll(IllegalStateException("TRANSLATION_PROCESS_UNAVAILABLE"), releaseBinding = true)
        }
    }

    fun call(
        owner: TranslationClientLifetime? = null,
        timeoutMs: Long? = null,
        onSuccess: (String) -> Unit,
        onFailure: (Throwable) -> Unit,
        invoke: (ITranslationProcessService, ITranslationResultCallback) -> Unit,
    ) {
        val call = PendingCall(nextCallId.getAndIncrement(), owner, onSuccess, onFailure, invoke, timeoutMs)
        AppLogger.info("Translation IPC call: id=${call.id} ownerClosed=${owner?.isClosed}")
        // 新调用到达即取消待执行的空闲解绑。
        mainHandler.removeCallbacks(idleUnbind)
        val connected: ITranslationProcessService?
        val shouldBind: Boolean
        synchronized(lock) {
            // 排队入口也检查关闭标记，防止 close 与首次 bind 同时发生时漏掉请求。
            if (owner?.isClosed == true) return
            // 远端进程卡住时排队无上限会持续占用内存，超出直接失败。
            if (service == null && queued.size >= MAX_QUEUED_CALLS) {
                mainHandler.post { onFailure(IllegalStateException("TRANSLATION_QUEUE_FULL")) }
                return
            }
            owner?.let(openOwners::add)
            connected = service
            if (connected == null) queued.addLast(call)
            // 并发首调只允许一次 bind，其余调用排队等待同一连接。
            shouldBind = connected == null && !binding
            if (shouldBind) binding = true
        }
        if (connected != null) {
            dispatch(connected, call)
        } else if (shouldBind) {
            bind()
        }
    }

    /** close 不得为了释放一个从未准备过的引擎而反向启动翻译进程。 */
    fun closeEngineIfConnected(clientId: String, owner: TranslationClientLifetime) = owner.close {
        val connected = synchronized(lock) {
            // 先撤掉未绑定调用，再清掉在途结束通道；旧结果不能触碰已关闭页面。
            queued.removeAll { it.owner === owner }
            activeCalls.entries.removeAll { it.value.owner === owner }
            openOwners.remove(owner)
            service
        }
        // 这里仍在 owner 锁内，真正发送 prepare 不会越过远端 close。
        if (connected != null) runCatching { connected.closeEngine(clientId) }
        scheduleIdleUnbindIfIdle()
    }

    private fun bind() {
        // 显式 Intent 配合非导出 Service，不接受其他应用的翻译请求。
        val didBind = runCatching {
            appContext.bindService(
                Intent(appContext, TranslationProcessService::class.java),
                connection,
                Context.BIND_AUTO_CREATE,
            )
        }.getOrDefault(false)
        if (didBind) {
            // 若空 Binder 回调已先结束连接，不得把 bound 逆向改回 true。
            synchronized(lock) { if (binding || service != null) bound = true }
            mainHandler.postDelayed(bindTimeout, BIND_TIMEOUT_MS)
        } else {
            failAll(IllegalStateException("TRANSLATION_PROCESS_BIND_FAILED"))
        }
    }

    private fun dispatch(remote: ITranslationProcessService, call: PendingCall) {
        // close 与真正发出 IPC 串行化，队列被连接回调取走后也不能绕过生命周期门。
        if (call.owner == null) dispatchOpen(remote, call)
        else call.owner.whileOpen { dispatchOpen(remote, call) }
    }

    private fun dispatchOpen(remote: ITranslationProcessService, call: PendingCall) {
        // 在发起 IPC 前登记失败通道，可覆盖调用期间的进程死亡。
        synchronized(lock) { activeCalls[call.id] = call }
        call.timeoutMs?.let { timeout ->
            // 远端无响应时按超时失败；之后到达的真实结果会被 complete 的一次性门丢弃。
            val timer = Runnable {
                complete(call.id) { call.onFailure(TimeoutException("TRANSLATION_CALL_TIMEOUT")) }
            }
            synchronized(lock) { callTimeouts[call.id] = timer }
            mainHandler.postDelayed(timer, timeout)
        }
        val callback = object : ITranslationResultCallback.Stub() {
            override fun onSuccess(value: String?) {
                AppLogger.info("Translation IPC success: id=${call.id}")
                complete(call.id) { call.onSuccess(value.orEmpty()) }
            }

            override fun onFailure(errorCode: String?) {
                AppLogger.error("Translation IPC failure: id=${call.id} code=$errorCode")
                complete(call.id) {
                    call.onFailure(IllegalStateException(errorCode.orEmpty().ifBlank {
                        "TRANSLATION_PROCESS_FAILED"
                    }))
                }
            }
        }
        try {
            call.invoke(remote, callback)
        } catch (error: RemoteException) {
            AppLogger.error("Translation IPC error: id=${call.id}", error)
            complete(call.id) { call.onFailure(error) }
        } catch (error: RuntimeException) {
            AppLogger.error("Translation IPC runtime error: id=${call.id}", error)
            complete(call.id) { call.onFailure(error) }
        }
    }

    private fun complete(id: Long, deliver: () -> Unit) {
        // 以 call id 作为一次性门，进程断开与正常回调竞态时只交付一次。
        val (completed, timer) = synchronized(lock) { activeCalls.remove(id) to callTimeouts.remove(id) }
        timer?.let(mainHandler::removeCallbacks)
        completed ?: return
        mainHandler.post {
            // 主线程投递本身也可能晚于 close，交付时仍需再次检查 owner。
            if (completed.owner == null) deliver() else completed.owner.whileOpen(deliver)
        }
        scheduleIdleUnbindIfIdle()
    }

    /** 没有排队、在途调用与打开的引擎时，延迟解绑；期间的新调用会取消它。 */
    private fun scheduleIdleUnbindIfIdle() {
        val idle = synchronized(lock) { bound && queued.isEmpty() && activeCalls.isEmpty() && openOwners.isEmpty() }
        if (idle) {
            mainHandler.removeCallbacks(idleUnbind)
            mainHandler.postDelayed(idleUnbind, IDLE_UNBIND_MS)
        }
    }

    private fun failAll(error: Throwable, releaseBinding: Boolean = false) {
        // 锁内只快照回调，真正通知放到主线程且移出锁外。
        val (failures, shouldUnbind) = synchronized(lock) {
            val unbind = releaseBinding && bound
            service = null
            binding = false
            bound = false
            val pending = buildList {
                while (queued.isNotEmpty()) add(queued.removeFirst())
                addAll(activeCalls.values)
            }
            activeCalls.clear()
            callTimeouts.values.forEach(mainHandler::removeCallbacks)
            callTimeouts.clear()
            pending to unbind
        }
        mainHandler.removeCallbacks(bindTimeout)
        // 旧连接先退订，后续用户操作才能建立唯一的新连接。
        if (shouldUnbind) runCatching { appContext.unbindService(connection) }
        // 断线失败同样可能晚于页面关闭，错误交付也服从 owner 生命周期。
        failures.forEach { call -> mainHandler.post {
            if (call.owner == null) call.onFailure(error) else call.owner.whileOpen { call.onFailure(error) }
        } }
    }

    private data class PendingCall(
        val id: Long,
        val owner: TranslationClientLifetime?,
        val onSuccess: (String) -> Unit,
        val onFailure: (Throwable) -> Unit,
        val invoke: (ITranslationProcessService, ITranslationResultCallback) -> Unit,
        val timeoutMs: Long? = null,
    )

    companion object {
        const val BIND_TIMEOUT_MS = 10_000L
        const val IDLE_UNBIND_MS = 60_000L
        const val MAX_QUEUED_CALLS = 64
        /** 查询类调用与语言识别应很快返回。 */
        const val QUERY_TIMEOUT_MS = 15_000L
        /** 单批翻译最多 96 段、16,000 字符，端侧推理留足余量。 */
        const val TRANSLATE_TIMEOUT_MS = 30_000L
        /** 创建 Translator 需加载约 30 MB 模型文件。 */
        const val PREPARE_TIMEOUT_MS = 60_000L
    }
}

class ProcessTranslationModelManager(
    private val connector: TranslationProcessConnector,
) : TranslationModelManager {
    override fun downloadedLanguageTags(callback: (Result<Set<String>>) -> Unit) {
        // 空字符串表示没有缓存模型，是首次安装的正常状态而不是协议错误。
        connector.call(
            onSuccess = { value ->
                val tags = value.lineSequence().filter(String::isNotBlank).toList()
                // 服务端只允许 BCP-47 标签；客户端再次校验，避免损坏载荷污染 UI 分组。
                if (tags.all(LANGUAGE_TAG::matches)) {
                    // Set 同时完成去重，UI 不依赖服务端返回顺序。
                    callback(Result.success(tags.toSet()))
                } else {
                    callback(Result.failure(IllegalStateException("INVALID_MODEL_LANGUAGE_LIST")))
                }
            },
            onFailure = { callback(Result.failure(it)) },
            timeoutMs = TranslationProcessConnector.QUERY_TIMEOUT_MS,
            invoke = { service, result -> service.downloadedModelLanguageTags(result) },
        )
    }

    override fun isDownloaded(languageTag: String, callback: (Result<Boolean>) -> Unit) {
        // AIDL 窄接口只返回字符串，布尔值必须严格解析而非默认 false。
        connector.call(
            onSuccess = { value ->
                val downloaded = value.toBooleanStrictOrNull()
                callback(downloaded?.let(Result.Companion::success)
                    ?: Result.failure(IllegalStateException("INVALID_MODEL_STATUS")))
            },
            onFailure = { callback(Result.failure(it)) },
            timeoutMs = TranslationProcessConnector.QUERY_TIMEOUT_MS,
            invoke = { service, result -> service.isModelDownloaded(languageTag, result) },
        )
    }

    override fun download(languageTag: String, wifiOnly: Boolean, callback: (Result<Unit>) -> Unit) {
        connector.call(
            onSuccess = { callback(Result.success(Unit)) },
            onFailure = { callback(Result.failure(it)) },
            invoke = { service, result -> service.downloadModel(languageTag, wifiOnly, result) },
        )
    }

    override fun delete(languageTag: String, callback: (Result<Unit>) -> Unit) {
        connector.call(
            onSuccess = { callback(Result.success(Unit)) },
            onFailure = { callback(Result.failure(it)) },
            timeoutMs = TranslationProcessConnector.QUERY_TIMEOUT_MS,
            invoke = { service, result -> service.deleteModel(languageTag, result) },
        )
    }

    private companion object {
        val LANGUAGE_TAG = Regex("^[A-Za-z]{2,3}(?:-[A-Za-z0-9]{2,8})*$")
    }
}

class ProcessPageLanguageIdentifier(
    private val connector: TranslationProcessConnector,
) : PageLanguageIdentifier {
    /** 空样本在进程内直接失败，避免为了无效输入启动远端 Service。 */
    override fun identify(text: String, callback: (Result<String>) -> Unit) {
        val sample = text.take(MAX_SAMPLE_LENGTH)
        if (sample.isBlank()) {
            callback(Result.failure(IllegalArgumentException("LANGUAGE_SAMPLE_REQUIRED")))
            return
        }
        // 页面文本只发送到同应用、非导出的 :translation 进程，不进入日志或持久化。
        connector.call(
            onSuccess = { callback(Result.success(it)) },
            onFailure = { callback(Result.failure(it)) },
            timeoutMs = TranslationProcessConnector.QUERY_TIMEOUT_MS,
            invoke = { service, result -> service.identifyLanguage(sample, result) },
        )
    }

    private companion object {
        const val MAX_SAMPLE_LENGTH = 4_000
    }
}

class ProcessTextTranslationEngine(
    private val connector: TranslationProcessConnector,
    private val targetLanguageTag: String,
) : TextTranslationEngine {
    // 随机 client id 隔离各 Tab 协调器的 Translator 实例和关闭语义。
    private val clientId = UUID.randomUUID().toString()
    // 回调与 UI 销毁可以交错，可见性门防止 close 后再发出新 IPC。
    private val lifetime = TranslationClientLifetime()

    /** 每次页面语种改变都携带新源标签，远端按 clientId 替换旧 Translator。 */
    override fun prepare(sourceLanguageTag: String, callback: (Result<Unit>) -> Unit) {
        if (lifetime.isClosed) return callback(Result.failure(IllegalStateException("TRANSLATOR_CLOSED")))
        connector.call(
            owner = lifetime,
            onSuccess = { callback(Result.success(Unit)) },
            onFailure = { callback(Result.failure(it)) },
            timeoutMs = TranslationProcessConnector.PREPARE_TIMEOUT_MS,
            invoke = { service, result ->
                service.prepareEngine(clientId, sourceLanguageTag, targetLanguageTag, result)
            },
        )
    }

    override fun translate(text: String, callback: (Result<String>) -> Unit) {
        if (lifetime.isClosed) return callback(Result.failure(IllegalStateException("TRANSLATOR_CLOSED")))
        connector.call(
            owner = lifetime,
            onSuccess = { callback(Result.success(it)) },
            onFailure = { callback(Result.failure(it)) },
            timeoutMs = TranslationProcessConnector.TRANSLATE_TIMEOUT_MS,
            invoke = { service, result -> service.translate(clientId, text, result) },
        )
    }

    override fun close() {
        // 从未连接时只收口本地状态，不为 close 单独启动进程。
        connector.closeEngineIfConnected(clientId, lifetime)
    }
}
