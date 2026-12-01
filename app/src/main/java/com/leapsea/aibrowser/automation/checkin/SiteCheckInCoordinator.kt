package com.leapsea.aibrowser.automation.checkin

import com.leapsea.aibrowser.core.AppLogger
import com.leapsea.aibrowser.domain.checkin.SiteCheckInConfigProvider
import com.leapsea.aibrowser.domain.checkin.SiteCheckInExecutor
import com.leapsea.aibrowser.domain.checkin.SiteCheckInPhase
import com.leapsea.aibrowser.domain.checkin.SiteCheckInRequest
import com.leapsea.aibrowser.domain.checkin.SiteCheckInResult
import com.leapsea.aibrowser.domain.checkin.SiteCheckInState
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet

/**
 * 进程内一次性签到状态机。任务不持久化：进程死亡即 OFF，不恢复、不补偿、不重试。
 * 每个异步回调都核对 requestId，防止旧 WebView 回调结束新请求。
 * 同时最多存在一个 active request，从源头避免多次点击。
 * 请求在 boundary 授权后即视为消费，后续错误不返还执行机会。
 * 无网络时既拒绝新请求，也结束已等待或已执行请求。
 * 网络恢复只影响下一次用户操作，不会从 OFF 复活旧请求。
 * group 在请求和真正执行前各校验一次，覆盖排队期间删除场景。
 * finish 先销毁宿主再发布 OFF，最后且仅一次释放自动浏览续作。
 * 最近结果仅是当前进程的观测值，不能作为冷启动恢复依据。
 * 不记录 URL、Cookie、用户名或页面文本，日志只包含 requestId/siteId/result。
 */
class SiteCheckInCoordinator(
    private val configProvider: SiteCheckInConfigProvider,
    private val executor: SiteCheckInExecutor,
    private val boundary: GroupAutomationBoundary,
    private val boundaryGroupKey: (String) -> String,
    private val isNetworkAvailable: () -> Boolean,
    private val groupExists: (String) -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
    private val requestIdFactory: () -> String = { UUID.randomUUID().toString() },
) : SiteCheckInExecutor.Callback {
    fun interface Listener {
        fun onSiteCheckInStateChanged(state: SiteCheckInState)
    }

    private val listeners = CopyOnWriteArraySet<Listener>()

    @Volatile
    private var state = SiteCheckInState()
    // completion 只在动作获得 boundary 后存在；PENDING 取消不能误续自动浏览。
    private var boundaryCompletion: (() -> Unit)? = null

    /**
     * sourceTabId/sourcePageUrl 只承载 Browser 的页面级撤销归属，不能改变 group 的执行边界。
     * 它们始终是进程内状态，OFF 终态保留仅供 UI 投影，冷启动不会借此恢复请求。
     */
    @Synchronized
    fun request(
        targetGroupId: String,
        siteId: String = SITE_NODELOC,
        sourceTabId: String? = null,
        sourcePageUrl: String? = null,
    ): String? {
        // 进程内同时最多一个 active request，连续点击开关不会创建多个动作。
        if (state.active) return null
        val immediateFailure = when {
            // 无网络或 group 已删除时立即 OFF，不建立等待恢复的队列。
            !isNetworkAvailable() -> SiteCheckInResult.NETWORK_UNAVAILABLE
            !groupExists(targetGroupId) -> SiteCheckInResult.TARGET_GROUP_REMOVED
            else -> null
        }
        if (immediateFailure != null) {
            publishOff(siteId, targetGroupId, immediateFailure, sourceTabId, sourcePageUrl)
            return null
        }
        val config = runCatching { configProvider.load(siteId) }.getOrElse {
            // 配置不可用时不使用自动浏览配置兜底，保持两个域的边界。
            publishOff(siteId, targetGroupId, SiteCheckInResult.HOST_UNAVAILABLE, sourceTabId, sourcePageUrl)
            return null
        }
        // requestId 在所有启动门通过后才生成，即时拒绝不会消耗可审计的一次请求身份。
        // 来源仅用于页面归属校验；执行器始终只绑定 targetGroupId 的隔离 Profile。
        val request = SiteCheckInRequest(
            requestIdFactory(), siteId, targetGroupId, sourceTabId, sourcePageUrl,
        )
        // 先发布 PENDING，即使 boundary 同步开始，监听者也能看到完整的单次状态流。
        update(request, SiteCheckInPhase.PENDING_BOUNDARY)
        // boundary 使用实际 Profile 身份；request 继续携带真实 group，供 Executor 绑定和 UI 展示。
        val submission = boundary.submitOnce(request.requestId, boundaryGroupKey(targetGroupId)) { completion ->
            // 只有 boundary 授权后才能创建 WebView，同 group 帖子在此前保持完整停留。
            startClaimedRequest(request, config, completion)
        }
        if (submission == GroupAutomationBoundary.Submission.DUPLICATE) {
            finish(request.requestId, SiteCheckInResult.SCRIPT_ERROR)
            return null
        }
        return request.requestId
    }

    @Synchronized
    fun cancel() {
        // 取消是本次请求的终态，网络恢复或 Activity 重建都不得恢复。
        state.requestId?.let { finish(it, SiteCheckInResult.USER_CANCELLED) }
    }

    @Synchronized
    fun onNetworkUnavailable() {
        state.requestId?.let { finish(it, SiteCheckInResult.NETWORK_UNAVAILABLE) }
    }

    @Synchronized
    fun onTargetGroupRemoved(groupId: String) {
        // 仅精确匹配目标 group，删除其他 group 不会影响已选 Profile。
        if (state.active && state.targetGroupId == groupId) {
            state.requestId?.let { finish(it, SiteCheckInResult.TARGET_GROUP_REMOVED) }
        }
    }

    fun currentState(): SiteCheckInState = state

    fun addListener(listener: Listener) {
        // 注册即回放当前快照，使 Service/UI 无需通过持久任务补齐进程内状态。
        listeners += listener
        // 初次回放也执行相同隔离，故障监听器不能让注册调用方崩溃。
        notifyListener(listener, state)
    }

    fun removeListener(listener: Listener) {
        listeners -= listener
    }

    override fun onPhaseChanged(requestId: String, phase: SiteCheckInPhase) {
        synchronized(this) {
            if (state.requestId != requestId || !state.active) return
            // 迟到阶段不能从 OFF 复活任务，也不能覆盖后续 requestId。
            // Executor 只允许发布阶段；Coordinator 不从阶段事件触发任何页面动作。
            state = state.copy(phase = phase, updatedAtEpochMs = clock())
        }
        notifyListeners()
    }

    override fun onFinished(requestId: String, result: SiteCheckInResult) {
        finish(requestId, result)
    }

    /** finish 对 requestId 幂等；取消 Handler 后的迟到回调不能重复释放边界。 */
    @Synchronized
    fun finish(requestId: String, result: SiteCheckInResult) {
        if (state.requestId != requestId || !state.active) return
        boundary.cancelPending(requestId)
        // 先中止 WebView Handler/JS 回调，再发布 OFF，防止终态后继续接触页面。
        executor.cancel(requestId)
        val completion = boundaryCompletion
        boundaryCompletion = null
        state = SiteCheckInState(
            requestId = requestId,
            siteId = state.siteId,
            targetGroupId = state.targetGroupId,
            sourceTabId = state.sourceTabId,
            sourcePageUrl = state.sourcePageUrl,
            phase = SiteCheckInPhase.OFF,
            result = result,
            updatedAtEpochMs = clock(),
        )
        AppLogger.info("SITE_CHECK_IN_FINISHED requestId=$requestId siteId=${state.siteId} result=$result")
        try {
            notifyListeners()
        } finally {
            // 即使未来通知实现意外抛错，boundary 也必须且只会在本次 finish 释放一次。
            completion?.invoke()
        }
    }

    @Synchronized
    private fun startClaimedRequest(
        request: SiteCheckInRequest,
        config: com.leapsea.aibrowser.domain.checkin.SiteCheckInConfig,
        completion: () -> Unit,
    ) {
        if (state.requestId != request.requestId || !state.active) {
            // 排队期间被取消的请求必须立即归还 boundary，且不创建宿主。
            completion()
            return
        }
        if (!groupExists(request.targetGroupId)) {
            // 二次检查覆盖“请求时存在、等待期间被删除”的时序。
            boundaryCompletion = completion
            finish(request.requestId, SiteCheckInResult.TARGET_GROUP_REMOVED)
            return
        }
        if (!isNetworkAvailable()) {
            // 断网可发生在等待帖子边界期间；不得因已排队而绕过启动门。
            boundaryCompletion = completion
            finish(request.requestId, SiteCheckInResult.NETWORK_UNAVAILABLE)
            return
        }
        // 进入 PREPARING 即表示本次尝试已消费；之后的任何失败都直接 OFF。
        boundaryCompletion = completion
        update(request, SiteCheckInPhase.PREPARING)
        executor.execute(request, config, this)
    }

    private fun update(request: SiteCheckInRequest, phase: SiteCheckInPhase) {
        state = SiteCheckInState(
            requestId = request.requestId,
            siteId = request.siteId,
            targetGroupId = request.targetGroupId,
            sourceTabId = request.sourceTabId,
            sourcePageUrl = request.sourcePageUrl,
            phase = phase,
            updatedAtEpochMs = clock(),
        )
        notifyListeners()
    }

    private fun publishOff(
        siteId: String,
        groupId: String,
        result: SiteCheckInResult,
        sourceTabId: String? = null,
        sourcePageUrl: String? = null,
    ) {
        // 即时拒绝没有 requestId，因为从未取得一次性执行权；结果仍供 UI 解释。
        state = SiteCheckInState(
            siteId = siteId,
            targetGroupId = groupId,
            sourceTabId = sourceTabId,
            sourcePageUrl = sourcePageUrl,
            phase = SiteCheckInPhase.OFF,
            result = result,
            updatedAtEpochMs = clock(),
        )
        notifyListeners()
    }

    private fun notifyListeners() {
        val snapshot = state
        // 每个监听器独立隔离，记录器或 UI 故障不会阻断其他观察者和自动浏览续作。
        listeners.forEach { listener -> notifyListener(listener, snapshot) }
    }

    private fun notifyListener(listener: Listener, snapshot: SiteCheckInState) {
        // snapshot 在调用前固定，慢监听器不会在一次循环中观察到不同 request。
        runCatching { listener.onSiteCheckInStateChanged(snapshot) }.onFailure {
            // 固定日志不包含 listener、页面、group 或异常消息，避免第三方异常泄露敏感状态。
            AppLogger.error("SITE_CHECK_IN_LISTENER_FAILED")
        }
    }

    companion object {
        const val SITE_NODELOC = "nodeloc"
    }
}
