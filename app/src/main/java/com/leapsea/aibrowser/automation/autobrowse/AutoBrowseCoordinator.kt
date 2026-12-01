package com.leapsea.aibrowser.automation.autobrowse

import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseState
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseMessage
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseQueueItem
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseStatus
import java.util.concurrent.CopyOnWriteArraySet

/**
 * 会话起点由可注入的单调时钟建立，状态推进不重新取时以覆盖加载、阅读与等待全部阶段。
 * Coordinator 只发布起点变化；PiP 的逐秒显示由其自身生命周期本地完成。
 */
class AutoBrowseCoordinator(
    private val monotonicNowNanos: () -> Long = System::nanoTime,
) {
    fun interface Listener {
        fun onAutoBrowseStateChanged(state: AutoBrowseState)
    }

    private val listeners = CopyOnWriteArraySet<Listener>()

    @Volatile
    private var state = AutoBrowseState()

    fun currentState(): AutoBrowseState = state

    fun addListener(listener: Listener) {
        listeners += listener
        listener.onAutoBrowseStateChanged(state)
    }

    fun removeListener(listener: Listener) {
        listeners -= listener
    }

    /**
     * 每轮启动都构造全新的会话状态，因此红包计数天然从零开始。
     * 红包回复授权由 UI 在启动瞬间显式传入，不能从上一轮终态或持久化设置推断。
     * Listener 只消费不可变快照，避免引擎与界面分别维护会话真相。
     */
    fun start(
        tabId: String,
        siteId: String,
        message: AutoBrowseMessage,
        redEnvelopeReplyEnabled: Boolean = false,
    ) {
        setState(
            AutoBrowseState(
                active = true,
                tabId = tabId,
                siteId = siteId,
                // 新会话必须重置起点；后续状态 copy 会保留它直到会话结束。
                startedAtMonotonicNanos = monotonicNowNanos(),
                status = AutoBrowseStatus.LOADING_LIST,
                message = message,
                redEnvelopeReplyEnabled = redEnvelopeReplyEnabled,
            )
        )
    }

    /**
     * 运行期更新保留调用方未传入的字段，使队列、阅读进度和红包计数能够独立推进。
     * 停止态拒绝迟到回调，防止 WebView 异步结果污染已经结束的会话摘要。
     * 计数由引擎在可观察提交点递增，Coordinator 不自行推断领取结果。
     */
    fun update(
        status: AutoBrowseStatus,
        message: AutoBrowseMessage,
        currentTopicId: String? = state.currentTopicId,
        currentTopicTitle: String? = state.currentTopicTitle,
        visitedCount: Int = state.visitedCount,
        restrictedCount: Int = state.restrictedCount,
        redEnvelopeReplyCount: Int = state.redEnvelopeReplyCount,
    ) {
        if (!state.active) return
        setState(
            state.copy(
                status = status,
                message = message,
                currentTopicId = currentTopicId,
                currentTopicTitle = currentTopicTitle,
                currentTopicDeadlineMonotonicNanos = state.currentTopicDeadlineMonotonicNanos
                    .takeIf { status == AutoBrowseStatus.READING_TOPIC },
                visitedCount = visitedCount,
                restrictedCount = restrictedCount,
                redEnvelopeReplyCount = redEnvelopeReplyCount,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
        )
    }

    /**
     * 阅读截止时间由状态事实源创建，PiP 与引擎因此共享同一单调时钟语义。
     * 普通 update 不得重新生成截止时间，否则计数、回复等并行状态更新会重置倒计时。
     */
    fun beginTopicReading(topicId: String, title: String, dwellTimeMs: Long) {
        if (!state.active) return
        require(topicId.isNotBlank()) { "topicId 不能为空" }
        require(dwellTimeMs > 0) { "dwellTimeMs 必须大于零" }
        val seconds = (dwellTimeMs + MILLIS_PER_SECOND - 1) / MILLIS_PER_SECOND
        setState(
            state.copy(
                status = AutoBrowseStatus.READING_TOPIC,
                message = AutoBrowseMessage.ReadingTopic(title, seconds),
                currentTopicId = topicId,
                currentTopicTitle = title,
                currentTopicDeadlineMonotonicNanos = monotonicNowNanos() + dwellTimeMs * NANOS_PER_MILLI,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
        )
    }

    /**
     * 终态保留本轮统计供用户核对，但必须清空公开回复授权与后续队列。
     * 下一轮 start 会创建新状态，旧计数不会跨会话累加。
     */
    fun stop(message: AutoBrowseMessage = AutoBrowseMessage.UserStopped, failed: Boolean = false) {
        setState(
            state.copy(
                active = false,
                // 停止态不保留运行时长事实，避免下轮或其他任务误继承旧会话。
                startedAtMonotonicNanos = null,
                status = if (failed) AutoBrowseStatus.FAILED else AutoBrowseStatus.STOPPED,
                message = message,
                // 自动化结束后不能让 UI 投影为下一次会话仍已授权。
                redEnvelopeReplyEnabled = false,
                currentTopicDeadlineMonotonicNanos = null,
                upcomingTopics = emptyList(),
                updatedAtEpochMs = System.currentTimeMillis(),
            )
        )
    }

    fun replaceUpcomingTopics(topics: List<AutoBrowseQueueItem>) {
        if (!state.active) return
        val bounded = topics.take(MAX_QUEUE_SNAPSHOT_SIZE).toList()
        if (state.upcomingTopics == bounded) return
        setState(
            state.copy(
                upcomingTopics = bounded,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
        )
    }

    /**
     * 会话中的即时撤销必须经由 Coordinator 广播，避免 WebView 回调继续沿用过期授权。
     */
    fun setRedEnvelopeReplyEnabled(enabled: Boolean) {
        if (!state.active || state.redEnvelopeReplyEnabled == enabled) return
        setState(
            state.copy(
                redEnvelopeReplyEnabled = enabled,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
        )
    }

    private fun setState(next: AutoBrowseState) {
        state = next
        listeners.forEach { it.onAutoBrowseStateChanged(next) }
    }

    private companion object {
        const val MAX_QUEUE_SNAPSHOT_SIZE = 200
        const val MILLIS_PER_SECOND = 1_000L
        const val NANOS_PER_MILLI = 1_000_000L
    }
}
