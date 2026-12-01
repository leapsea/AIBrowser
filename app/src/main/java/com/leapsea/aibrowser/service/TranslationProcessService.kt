package com.leapsea.aibrowser.service

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.leapsea.aibrowser.data.translation.MlKitPageLanguageIdentifier
import com.leapsea.aibrowser.data.translation.MlKitTextTranslationEngine
import com.leapsea.aibrowser.data.translation.MlKitTranslationModelManager
import com.leapsea.aibrowser.domain.translation.TextTranslationEngine
import com.leapsea.aibrowser.domain.translation.TranslationModelRequirementPolicy
import com.leapsea.aibrowser.translation.ITranslationProcessService
import com.leapsea.aibrowser.translation.ITranslationResultCallback

/**
 * 只在用户明确触发翻译后启动的 ML Kit 宿主。
 *
 * Service 与 ML Kit 初始化 Provider 同处 :translation；浏览器 :web 进程只持有 AIDL 代理，
 * 因此普通浏览、设置首页和自动化都不会装载 Translator 或触发模型状态查询。
 */
class TranslationProcessService : Service() {
    // ML Kit Task 的创建、回调和 Translator 表更新都串行在主线程。
    private val mainHandler = Handler(Looper.getMainLooper())
    // 第一个模型操作前不创建 SDK manager。
    private val modelManager by lazy { MlKitTranslationModelManager() }
    // 识别器也延迟到用户触发翻译后创建，普通浏览不会装载其端侧模型。
    private val languageIdentifierDelegate = lazy { MlKitPageLanguageIdentifier() }
    // 实例只存活于 :translation 进程，不序列化页面文本或浏览状态。
    private val engines = linkedMapOf<String, EngineEntry>()
    // 每次 prepare 都有独立代次；close 或新语种准备会使旧异步模型查询失效。
    private val preparations = linkedMapOf<String, Long>()
    private var preparationSequence = 0L

    private val binder = object : ITranslationProcessService.Stub() {
        override fun downloadedModelLanguageTags(callback: ITranslationResultCallback?) {
            onMain(callback) {
                // 换行分隔只承载经过语言标签校验的短值，不传递 SDK 模型对象或路径。
                modelManager.downloadedLanguageTags { result ->
                    reply(callback, result.map { tags -> tags.sorted().joinToString("\n") })
                }
            }
        }

        override fun isModelDownloaded(languageTag: String?, callback: ITranslationResultCallback?) {
            onMain(callback) {
                val tag = requireLanguageTag(languageTag)
                modelManager.isDownloaded(tag) { result ->
                    reply(callback, result.map(Boolean::toString))
                }
            }
        }

        override fun downloadModel(
            languageTag: String?,
            wifiOnly: Boolean,
            callback: ITranslationResultCallback?,
        ) {
            onMain(callback) {
                val tag = requireLanguageTag(languageTag)
                modelManager.download(tag, wifiOnly) { result -> reply(callback, result.map { "" }) }
            }
        }

        override fun deleteModel(languageTag: String?, callback: ITranslationResultCallback?) {
            onMain(callback) {
                val tag = requireLanguageTag(languageTag)
                modelManager.delete(tag) { result -> reply(callback, result.map { "" }) }
            }
        }

        override fun identifyLanguage(text: String?, callback: ITranslationResultCallback?) {
            onMain(callback) {
                // Binder 载荷限制与 WebView 侧一致，服务端不能信任客户端已完成截断。
                val sample = requireNotNull(text) { "LANGUAGE_SAMPLE_REQUIRED" }
                require(sample.length <= MAX_LANGUAGE_SAMPLE_LENGTH) { "LANGUAGE_SAMPLE_TOO_LARGE" }
                languageIdentifierDelegate.value.identify(sample) { result -> reply(callback, result) }
            }
        }

        override fun prepareEngine(
            clientId: String?,
            sourceLanguageTag: String?,
            targetLanguageTag: String?,
            callback: ITranslationResultCallback?,
        ) {
            onMain(callback) {
                val id = requireClientId(clientId)
                val sourceTag = requireLanguageTag(sourceLanguageTag)
                val targetTag = requireLanguageTag(targetLanguageTag)
                require(sourceTag != targetTag) { "SOURCE_EQUALS_TARGET" }
                // 模型查询是异步操作，不能只在进入 prepare 时检查客户端是否存在。
                val preparation = ++preparationSequence
                preparations[id] = preparation
                // UI 已完成一次检查；Service 再验证可阻断删除模型与启动翻译之间的竞态。
                modelManager.downloadedLanguageTags { downloadedResult ->
                    // close 删除当前代次，或后续 prepare 替换它，旧查询都不得重新创建引擎。
                    if (preparations[id] != preparation) {
                        replyFailure(requireNotNull(callback), IllegalStateException("TRANSLATOR_CLOSED"))
                        return@downloadedLanguageTags
                    }
                    downloadedResult.fold(
                        onSuccess = { downloaded ->
                            val missing = TranslationModelRequirementPolicy.missingLanguageTags(
                                sourceTag,
                                targetTag,
                                downloaded,
                            )
                            if (missing.isNotEmpty()) {
                                // 错误只返回缺失标签，不返回模型路径或 SDK 私有状态。
                                replyFailure(
                                    requireNotNull(callback),
                                    IllegalStateException("MODEL_NOT_DOWNLOADED:${missing.sorted().joinToString(",")}"),
                                )
                                return@fold
                            }
                            val current = engines[id]
                            // 同一 clientId 复用完全一致的语种组合，切换源语言则先释放旧实例。
                            val engine = if (current?.matches(sourceTag, targetTag) == true) {
                                current.engine
                            } else {
                                current?.engine?.close()
                                MlKitTextTranslationEngine(sourceTag, targetTag).also {
                                    engines[id] = EngineEntry(sourceTag, targetTag, it)
                                }
                            }
                            // SDK 准备回调也可能晚于 close，成功结果仅属于当前语种请求。
                            engine.prepare(sourceTag) { result ->
                                if (preparations[id] == preparation) reply(callback, result.map { "" })
                            }
                        },
                        onFailure = { replyFailure(requireNotNull(callback), it) },
                    )
                }
            }
        }

        override fun translate(
            clientId: String?,
            text: String?,
            callback: ITranslationResultCallback?,
        ) {
            onMain(callback) {
                val id = requireClientId(clientId)
                val input = requireNotNull(text) { "TEXT_REQUIRED" }
                // 限制单次 Binder 载荷，上层已按页面文本节点分批。
                require(input.length <= MAX_TEXT_LENGTH) { "TEXT_TOO_LARGE" }
                val engine = requireNotNull(engines[id]?.engine) { "ENGINE_NOT_PREPARED" }
                engine.translate(input) { result -> reply(callback, result) }
            }
        }

        override fun closeEngine(clientId: String?) {
            // close 是单向幂等操作，无效 id 不得终止服务主线程。
            mainHandler.post {
                runCatching { requireClientId(clientId) }
                    .getOrNull()
                    ?.let { id ->
                        // 先使所有在途准备失效，再释放已有 Translator，防止异步复活。
                        preparations.remove(id)
                        engines.remove(id)?.engine?.close()
                    }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        // 进程退出前主动关闭端侧 Translator，释放原生模型资源。
        engines.values.forEach { runCatching { it.engine.close() } }
        engines.clear()
        // 销毁后即使 SDK 仍交付模型查询，也找不到有效准备代次。
        preparations.clear()
        if (languageIdentifierDelegate.isInitialized()) languageIdentifierDelegate.value.close()
        super.onDestroy()
    }

    private fun onMain(callback: ITranslationResultCallback?, block: () -> Unit) {
        if (callback == null) return
        // 参数校验异常也统一转换为稳定的 AIDL 失败回调。
        mainHandler.post {
            runCatching(block).onFailure { error -> replyFailure(callback, error) }
        }
    }

    private fun <T> reply(callback: ITranslationResultCallback?, result: Result<T>) {
        if (callback == null) return
        result.fold(
            onSuccess = { value -> runCatching { callback.onSuccess(value?.toString().orEmpty()) } },
            onFailure = { error -> replyFailure(callback, error) },
        )
    }

    private fun replyFailure(callback: ITranslationResultCallback, error: Throwable) {
        // 错误载荷限长，不将堆栈、页面内容或 SDK 内部对象传回 UI 进程。
        val code = error.message?.take(MAX_ERROR_LENGTH).orEmpty().ifBlank {
            error.javaClass.simpleName.ifBlank { "TRANSLATION_FAILED" }
        }
        runCatching { callback.onFailure(code) }
    }

    private fun requireLanguageTag(value: String?): String = value
        ?.trim()
        ?.takeIf(LANGUAGE_TAG::matches)
        ?: throw IllegalArgumentException("INVALID_LANGUAGE_TAG")

    private fun requireClientId(value: String?): String = value
        ?.takeIf { it.length in 1..MAX_CLIENT_ID_LENGTH }
        ?: throw IllegalArgumentException("INVALID_CLIENT_ID")

    private data class EngineEntry(
        val sourceLanguageTag: String,
        val targetLanguageTag: String,
        val engine: TextTranslationEngine,
    ) {
        fun matches(sourceTag: String, targetTag: String): Boolean =
            sourceLanguageTag == sourceTag && targetLanguageTag == targetTag
    }

    private companion object {
        const val MAX_TEXT_LENGTH = 2_000
        const val MAX_LANGUAGE_SAMPLE_LENGTH = 4_000
        const val MAX_CLIENT_ID_LENGTH = 64
        const val MAX_ERROR_LENGTH = 160
        val LANGUAGE_TAG = Regex("^[A-Za-z]{2,3}(?:-[A-Za-z0-9]{2,8})*$")
    }
}
