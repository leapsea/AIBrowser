package com.leapsea.aibrowser.ui.automation

import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseMessage
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseState
import com.leapsea.aibrowser.domain.automation.AutomationSession
import com.leapsea.aibrowser.domain.automation.AvailablePageAutomation
import com.leapsea.aibrowser.domain.checkin.SiteCheckInState

/**
 * 自动化菜单的无 Android 状态投影。
 *
 * Activity 只提供各协调器的只读快照；这里集中决定任务归属、控件可用性和状态优先级，
 * 不读取 View、Context 或资源文案，因此多 Tab 与权限竞争规则可由普通 JVM 测试覆盖。
 */
object AutomationMenuStateProjector {
    fun projectOverview(
        currentTabId: String?,
        sessions: List<AutomationSession>,
        autoBrowseState: AutoBrowseState,
        checkInState: SiteCheckInState,
    ): AutomationMenuOverview {
        val ruleActive = sessions.any { it.tabId == currentTabId && it.active }
        val autoBrowseActive = autoBrowseState.active && autoBrowseState.tabId == currentTabId
        val checkInActive = checkInState.active && checkInState.sourceTabId == currentTabId
        val pageAutomationActive = ruleActive || autoBrowseActive
        return AutomationMenuOverview(
            activeTabIds = buildSet {
                sessions.filter(AutomationSession::active).mapTo(this, AutomationSession::tabId)
                autoBrowseState.tabId?.takeIf { autoBrowseState.active }?.let(::add)
                checkInState.sourceTabId?.takeIf { checkInState.active }?.let(::add)
            },
            ruleActive = ruleActive,
            autoBrowseActiveAnywhere = autoBrowseState.active,
            autoBrowseActive = autoBrowseActive,
            autoBrowseMessage = autoBrowseState.message,
            checkInActive = checkInActive,
            pageAutomationActive = pageAutomationActive,
            floatingBallActive = pageAutomationActive || checkInActive,
            hasAnyActiveTask = autoBrowseState.active || sessions.any(AutomationSession::active) || checkInState.active,
            queueVisible = autoBrowseActive,
            queueSize = autoBrowseState.upcomingTopics.size,
        )
    }

    /** 状态优先级保持网络、运行中、待权限、跨 Tab 占用、可启动的既有交互顺序。 */
    fun projectRuleControl(
        overview: AutomationMenuOverview,
        automation: AvailablePageAutomation,
        awaitingNotificationPermission: Boolean,
        networkAvailable: Boolean,
    ): AutomationRuleControlProjection {
        val nodeLocBusyElsewhere = automation == AvailablePageAutomation.NodeLocAutoBrowse &&
            overview.autoBrowseActiveAnywhere && !overview.autoBrowseActive
        val status = when {
            !networkAvailable -> AutomationRuleStatusProjection.NetworkUnavailable
            overview.autoBrowseActive -> AutomationRuleStatusProjection.AutoBrowse(overview.autoBrowseMessage)
            overview.ruleActive -> AutomationRuleStatusProjection.RuleRunning
            awaitingNotificationPermission -> AutomationRuleStatusProjection.AwaitingNotificationPermission
            nodeLocBusyElsewhere -> AutomationRuleStatusProjection.NodeLocBusyElsewhere
            else -> AutomationRuleStatusProjection.Available
        }
        return AutomationRuleControlProjection(
            enabled = networkAvailable &&
                (!nodeLocBusyElsewhere || overview.pageAutomationActive) &&
                !awaitingNotificationPermission,
            checked = overview.pageAutomationActive || awaitingNotificationPermission,
            status = status,
        )
    }
}

/** 同一份总览同时驱动 Tab 徽标、浮球、任务小窗和自动浏览队列。 */
data class AutomationMenuOverview(
    val activeTabIds: Set<String>,
    val ruleActive: Boolean,
    /** 全局运行标记与当前 Tab 归属分开，避免把其他 Tab 的任务误投影为当前页选中。 */
    val autoBrowseActiveAnywhere: Boolean,
    val autoBrowseActive: Boolean,
    val autoBrowseMessage: AutoBrowseMessage,
    val checkInActive: Boolean,
    val pageAutomationActive: Boolean,
    val floatingBallActive: Boolean,
    val hasAnyActiveTask: Boolean,
    val queueVisible: Boolean,
    val queueSize: Int,
)

data class AutomationRuleControlProjection(
    val enabled: Boolean,
    val checked: Boolean,
    val status: AutomationRuleStatusProjection,
)

/** 文案仍由 Android 适配层本地化；ReadingTopic 原始载荷不得在投影层截断。 */
sealed interface AutomationRuleStatusProjection {
    data object NetworkUnavailable : AutomationRuleStatusProjection
    data class AutoBrowse(val message: AutoBrowseMessage) : AutomationRuleStatusProjection
    data object RuleRunning : AutomationRuleStatusProjection
    data object AwaitingNotificationPermission : AutomationRuleStatusProjection
    data object NodeLocBusyElsewhere : AutomationRuleStatusProjection
    data object Available : AutomationRuleStatusProjection
}
