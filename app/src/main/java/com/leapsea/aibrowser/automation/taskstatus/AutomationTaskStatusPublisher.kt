package com.leapsea.aibrowser.automation.taskstatus

import com.leapsea.aibrowser.automation.AutomationSessionCoordinator
import com.leapsea.aibrowser.automation.autobrowse.AutoBrowseCoordinator
import com.leapsea.aibrowser.automation.checkin.SiteCheckInCoordinator
import com.leapsea.aibrowser.domain.automation.AutomationRepository
import com.leapsea.aibrowser.domain.automation.AutomationSession
import com.leapsea.aibrowser.domain.automation.SessionStatus
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseState
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseStatus
import com.leapsea.aibrowser.domain.checkin.SiteCheckInPhase
import com.leapsea.aibrowser.domain.checkin.SiteCheckInState
import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskKind
import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskOverview
import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskPhase
import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskProgress
import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskSnapshot
import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskStatusRepository
import com.leapsea.aibrowser.domain.taskstatus.MAX_PRESENTED_AUTOMATION_TASKS
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 汇总所有执行器状态，向 PiP、通知和未来桌面组件发布同一份脱敏快照。
 *
 * 本类是运行时态状态的单一发布入口，职责如下：
 * - 监听会话、自动浏览、签到三类状态变更；
 * - 合成对外展示用的任务总览；
 * - 脱敏后下发给观察者，避免将会话内部上下文暴露给 UI。
 * 监听器消费是幂等触发的，发布层不主动补偿或重演旧快照。
 */
class AutomationTaskStatusPublisher(
    private val sessionCoordinator: AutomationSessionCoordinator,
    private val autoBrowseCoordinator: AutoBrowseCoordinator,
    private val siteCheckInCoordinator: SiteCheckInCoordinator,
    private val automationRepository: AutomationRepository,
    private val snapshotRepository: AutomationTaskStatusRepository,
) : AutomationSessionCoordinator.Listener,
    AutoBrowseCoordinator.Listener,
    SiteCheckInCoordinator.Listener {
    fun interface Listener {
        fun onTaskOverviewChanged(overview: AutomationTaskOverview)
    }

    private val started = AtomicBoolean(false)
    private val listeners = CopyOnWriteArraySet<Listener>()
    private val stateLock = Any()

    @Volatile
    private var sessions: List<AutomationSession> = emptyList()

    @Volatile
    private var autoBrowseState: AutoBrowseState = AutoBrowseState()

    @Volatile
    private var siteCheckInState: SiteCheckInState = SiteCheckInState()
    // 这是实时进程状态；Publisher 不用旧 snapshot 恢复签到请求。

    @Volatile
    // 快照仓储只服务当前进程内的展示消费者；绝不把旧值当作新进程任务恢复源。
    private var overview: AutomationTaskOverview = AutomationTaskOverview()

    // 首次发布必须覆盖任何迁移期遗留值；之后才允许以相等快照去重，避免重复刷新展示层。
    private var hasPublishedOverview = false

    /**
     * 启动监听链并执行首次发布。
     * start 需幂等，重复调用不应重复订阅来源监听器。
     * 首次发布发生在三类来源都已监听完成后，避免缺段状态。
     */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        sessionCoordinator.addListener(this)
        autoBrowseCoordinator.addListener(this)
        siteCheckInCoordinator.addListener(this)
        // 三个数据源首次回调完成后再统一发布脱敏快照。
        publish()
    }

    fun currentOverview(): AutomationTaskOverview {
        start()
        return overview
    }

    /**
     * 新监听者先拿到当前快照；随后收到增量变更。
     * 这样 UI 在首次附着时可同步显示当前可见任务状态。
     */
    fun addListener(listener: Listener) {
        start()
        listeners += listener
        listener.onTaskOverviewChanged(overview)
    }

    fun removeListener(listener: Listener) {
        listeners -= listener
    }

    override fun onSessionsChanged(sessions: List<AutomationSession>) {
        this.sessions = sessions
        publish()
    }

    override fun onAutoBrowseStateChanged(state: AutoBrowseState) {
        autoBrowseState = state
        publish()
    }

    override fun onSiteCheckInStateChanged(state: SiteCheckInState) {
        // OFF 仍会触发 publish，从 PiP/Widget 快照立即移除已结束任务。
        siteCheckInState = state
        publish()
    }

    private fun publish() = synchronized(stateLock) {
        val next = buildOverview(sessions, autoBrowseState, siteCheckInState)
        if (hasPublishedOverview && next == overview) return@synchronized
        overview = next
        snapshotRepository.saveOverview(next)
        hasPublishedOverview = true
        listeners.forEach { listener -> listener.onTaskOverviewChanged(next) }
    }

    private fun buildOverview(
        sessions: List<AutomationSession>,
        autoBrowseState: AutoBrowseState,
        siteCheckInState: SiteCheckInState,
    ): AutomationTaskOverview {
        val tasks = buildList {
            if (autoBrowseState.active) add(autoBrowseTask(autoBrowseState))
            // 签到是独立 kind，不再伪装成 AUTO_BROWSE/CHECKING_IN。
            if (siteCheckInState.active) add(siteCheckInTask(siteCheckInState))
            sessions.asSequence()
                .filter(AutomationSession::active)
                .sortedByDescending(AutomationSession::updatedAtEpochMs)
                .map(::structuredTask)
                .take(MAX_PRESENTED_AUTOMATION_TASKS - size)
                .forEach(::add)
        }
        return AutomationTaskOverview(
            tasks = tasks,
            updatedAtEpochMs = tasks.maxOfOrNull(AutomationTaskSnapshot::updatedAtEpochMs)
                ?: System.currentTimeMillis(),
        )
    }

    private fun siteCheckInTask(state: SiteCheckInState): AutomationTaskSnapshot {
        val requestId = requireNotNull(state.requestId)
        val targetGroupId = requireNotNull(state.targetGroupId)
        val siteId = state.siteId.orEmpty().ifBlank { "site-check-in" }
        // 快照不包含入口 URL、Cookie、group 名或页面文本，只保留稳定 ID。
        return AutomationTaskSnapshot(
            taskId = "check-in:$requestId",
            // v1 快照只有 tabId 展示槽位；此值是 group/Profile ID，不得解释为真实 Tab 或 URL。
            tabId = targetGroupId,
            kind = AutomationTaskKind.SITE_CHECK_IN,
            phase = state.phase.toPresentationPhase(),
            sourceId = siteId.singleLine(MAX_SOURCE_LENGTH),
            displayLabel = siteId.toDisplayLabel(),
            // 一次任务在完成前不推测百分比，终态直接从 overview 移除。
            progress = AutomationTaskProgress(0, null, 0),
            updatedAtEpochMs = state.updatedAtEpochMs,
        )
    }

    private fun autoBrowseTask(state: AutoBrowseState): AutomationTaskSnapshot {
        val tabId = requireNotNull(state.tabId)
        val siteId = state.siteId.orEmpty().ifBlank { "auto-browse" }
        return AutomationTaskSnapshot(
            taskId = "auto:$tabId",
            tabId = tabId,
            kind = AutomationTaskKind.AUTO_BROWSE,
            phase = state.status.toPresentationPhase(),
            sourceId = siteId.singleLine(MAX_SOURCE_LENGTH),
            displayLabel = siteId.toDisplayLabel(),
            statusMessage = state.currentTopicTitle?.singleLine(MAX_LABEL_LENGTH),
            progress = AutomationTaskProgress(
                completedUnits = state.visitedCount,
                totalUnits = null,
                skippedUnits = state.restrictedCount,
            ),
            updatedAtEpochMs = state.updatedAtEpochMs,
            // 只把自动浏览会话的单调起点投影给 PiP；其他 kind 不应携带此运行时事实。
            startedAtMonotonicNanos = state.startedAtMonotonicNanos,
            // 截止点由引擎建立，展示层只根据同一单调时钟投影剩余秒数。
            currentStepDeadlineAtMonotonicNanos = state.currentTopicDeadlineMonotonicNanos,
        )
    }

    private fun structuredTask(session: AutomationSession): AutomationTaskSnapshot {
        val rule = automationRepository.findRule(session.ruleId)
        val statusMessage = session.lastMessage?.takeIf { msg ->
            // 只向外部快照暴露显式的用户消息；过滤掉 Coordinator 的内部同步代码。
            msg.isNotEmpty() && msg.all { !it.isUpperCase() || it.isWhitespace() }
        }?.singleLine(MAX_LABEL_LENGTH)

        return AutomationTaskSnapshot(
            taskId = "rule:${session.tabId}",
            tabId = session.tabId,
            kind = AutomationTaskKind.STRUCTURED_RULE,
            phase = when (session.status) {
                SessionStatus.WAITING_FOR_BROWSER -> AutomationTaskPhase.WAITING_FOR_BROWSER
                else -> AutomationTaskPhase.RUNNING
            },
            sourceId = session.ruleId.singleLine(MAX_SOURCE_LENGTH),
            displayLabel = (rule?.name ?: session.ruleId).singleLine(MAX_LABEL_LENGTH),
            statusMessage = statusMessage,
            progress = AutomationTaskProgress(
                completedUnits = session.nextStepIndex.coerceAtLeast(0),
                totalUnits = rule?.steps?.size,
                skippedUnits = 0,
            ),
            updatedAtEpochMs = session.updatedAtEpochMs,
        )
    }

    private fun AutoBrowseStatus.toPresentationPhase(): AutomationTaskPhase = when (this) {
        AutoBrowseStatus.STOPPED, AutoBrowseStatus.FAILED -> AutomationTaskPhase.WAITING
        AutoBrowseStatus.LOADING_LIST, AutoBrowseStatus.LOADING_TOPIC -> AutomationTaskPhase.LOADING
        AutoBrowseStatus.EXTRACTING_LIST -> AutomationTaskPhase.EXTRACTING
        AutoBrowseStatus.CHECKING_ACCESS -> AutomationTaskPhase.CHECKING
        AutoBrowseStatus.READING_TOPIC -> AutomationTaskPhase.RUNNING
        AutoBrowseStatus.WAITING_FOR_LIST_RELOAD -> AutomationTaskPhase.WAITING
    }

    private fun SiteCheckInPhase.toPresentationPhase(): AutomationTaskPhase = when (this) {
        // PENDING 表示等待同 group 帖子边界，不能展示为已经执行点击。
        SiteCheckInPhase.OFF, SiteCheckInPhase.PENDING_BOUNDARY -> AutomationTaskPhase.WAITING
        SiteCheckInPhase.PREPARING -> AutomationTaskPhase.LOADING
        SiteCheckInPhase.EXECUTING, SiteCheckInPhase.VERIFYING -> AutomationTaskPhase.CHECKING_IN
    }

    private fun String.toDisplayLabel(): String = when (lowercase()) {
        "nodeloc" -> "NodeLoc"
        else -> singleLine(MAX_LABEL_LENGTH)
    }

    private fun String.singleLine(maxLength: Int): String =
        replace(Regex("\\s+"), " ").trim().take(maxLength).ifBlank { "Automation" }

    private companion object {
        const val MAX_SOURCE_LENGTH = 160
        const val MAX_LABEL_LENGTH = 80
    }
}
