package com.leapsea.aibrowser.ui.automation

import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseMessage
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseQueueItem
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseState
import com.leapsea.aibrowser.domain.automation.AutomationRule
import com.leapsea.aibrowser.domain.automation.AutomationSession
import com.leapsea.aibrowser.domain.automation.AvailablePageAutomation
import com.leapsea.aibrowser.domain.automation.SessionStatus
import com.leapsea.aibrowser.domain.checkin.SiteCheckInPhase
import com.leapsea.aibrowser.domain.checkin.SiteCheckInState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 直接验证菜单状态矩阵，避免用 Activity 源码字符串间接证明多任务优先级。
 * 每个用例只改变一个竞争条件，使权限、网络与跨 Tab 归属的回归原因可定位。
 */
class AutomationMenuStateProjectorTest {
    @Test
    fun `idle overview exposes no task surface`() {
        // 冷启动空态不能显示小窗、队列或活跃浮球，也不能产生幽灵徽标。
        val overview = overview()

        assertTrue(overview.activeTabIds.isEmpty())
        assertFalse(overview.pageAutomationActive)
        assertFalse(overview.floatingBallActive)
        assertFalse(overview.hasAnyActiveTask)
        assertFalse(overview.queueVisible)
        assertEquals(0, overview.queueSize)
    }

    @Test
    fun `overview aggregates active owners and keeps current tab controls independent`() {
        // 徽标集合包含三类全局任务，但当前页开关只能读取自身规则会话。
        val overview = AutomationMenuStateProjector.projectOverview(
            currentTabId = "tab-current",
            sessions = listOf(session("tab-current", active = true), session("tab-idle", active = false)),
            autoBrowseState = autoBrowse("tab-auto", active = true, queueSize = 2),
            checkInState = checkIn("tab-check-in", active = true),
        )

        assertEquals(setOf("tab-current", "tab-auto", "tab-check-in"), overview.activeTabIds)
        assertTrue(overview.ruleActive)
        assertFalse(overview.autoBrowseActive)
        assertFalse(overview.checkInActive)
        assertTrue(overview.pageAutomationActive)
        assertTrue(overview.floatingBallActive)
        assertTrue(overview.hasAnyActiveTask)
        assertFalse(overview.queueVisible)
        assertEquals(2, overview.queueSize)
    }

    @Test
    fun `current auto browse owns floating ball and exposes its queue`() {
        // 队列入口属于来源 Tab；后台 Tab 的自动浏览不能占用当前页面板空间。
        val overview = overview(autoBrowseState = autoBrowse("tab-current", active = true, queueSize = 3))

        assertTrue(overview.autoBrowseActive)
        assertTrue(overview.pageAutomationActive)
        assertTrue(overview.floatingBallActive)
        assertTrue(overview.queueVisible)
        assertEquals(3, overview.queueSize)
    }

    @Test
    fun `check in activates floating ball without checking page automation`() {
        // 签到参与浮球总状态，但不是页面规则 Switch 的第二个真值源。
        val overview = overview(checkInState = checkIn("tab-current", active = true))

        assertTrue(overview.checkInActive)
        assertFalse(overview.pageAutomationActive)
        assertTrue(overview.floatingBallActive)
    }

    @Test
    fun `network failure has priority over running state and disables control`() {
        // 断网需要覆盖可能滞后的运行文案，同时保留已运行任务的选中投影。
        val state = AutomationMenuStateProjector.projectRuleControl(
            overview = overview(autoBrowseState = autoBrowse("tab-current", active = true)),
            automation = AvailablePageAutomation.NodeLocAutoBrowse,
            awaitingNotificationPermission = false,
            networkAvailable = false,
        )

        assertFalse(state.enabled)
        assertTrue(state.checked)
        assertEquals(AutomationRuleStatusProjection.NetworkUnavailable, state.status)
    }

    @Test
    fun `reading payload reaches renderer unchanged while auto browse owns current tab`() {
        // 标题截断只允许发生在 View；秒数和完整标题必须原样通过状态边界。
        val message = AutoBrowseMessage.ReadingTopic("很长的主题标题", 23)
        val autoBrowseState = autoBrowse("tab-current", active = true, message = message)

        val state = AutomationMenuStateProjector.projectRuleControl(
            overview = overview(autoBrowseState = autoBrowseState),
            automation = AvailablePageAutomation.NodeLocAutoBrowse,
            awaitingNotificationPermission = false,
            networkAvailable = true,
        )

        assertEquals(AutomationRuleStatusProjection.AutoBrowse(message), state.status)
        assertTrue(state.enabled)
        assertTrue(state.checked)
    }

    @Test
    fun `pending permission checks and disables otherwise available rule`() {
        // 系统弹框期间 checked 表达用户已提交意图，disabled 防止第二次提交覆盖槽位。
        val state = AutomationMenuStateProjector.projectRuleControl(
            overview = overview(),
            automation = AvailablePageAutomation.StructuredRule(rule()),
            awaitingNotificationPermission = true,
            networkAvailable = true,
        )

        assertFalse(state.enabled)
        assertTrue(state.checked)
        assertEquals(AutomationRuleStatusProjection.AwaitingNotificationPermission, state.status)
    }

    @Test
    fun `running structured rule stays enabled and checked for its owning tab`() {
        // 运行态仍允许用户通过同一开关暂停，不能像待权限状态一样被禁用。
        val state = AutomationMenuStateProjector.projectRuleControl(
            overview = overview(sessions = listOf(session("tab-current", active = true))),
            automation = AvailablePageAutomation.StructuredRule(rule()),
            awaitingNotificationPermission = false,
            networkAvailable = true,
        )

        assertTrue(state.enabled)
        assertTrue(state.checked)
        assertEquals(AutomationRuleStatusProjection.RuleRunning, state.status)
    }

    @Test
    fun `node loc busy in another tab is visible but cannot be started`() {
        // NodeLoc 自动浏览是全局单实例，观察 Tab 只能看到占用说明。
        val otherTabState = autoBrowse("tab-other", active = true)
        val state = AutomationMenuStateProjector.projectRuleControl(
            overview = overview(autoBrowseState = otherTabState),
            automation = AvailablePageAutomation.NodeLocAutoBrowse,
            awaitingNotificationPermission = false,
            networkAvailable = true,
        )

        assertFalse(state.enabled)
        assertFalse(state.checked)
        assertEquals(AutomationRuleStatusProjection.NodeLocBusyElsewhere, state.status)
    }

    @Test
    fun `structured rule stays available while node loc runs in another tab`() {
        // 跨 Tab 单实例限制仅属于 NodeLoc，不得扩大为所有结构化规则的全局锁。
        val otherTabState = autoBrowse("tab-other", active = true)
        val state = AutomationMenuStateProjector.projectRuleControl(
            overview = overview(autoBrowseState = otherTabState),
            automation = AvailablePageAutomation.StructuredRule(rule()),
            awaitingNotificationPermission = false,
            networkAvailable = true,
        )

        assertTrue(state.enabled)
        assertFalse(state.checked)
        assertEquals(AutomationRuleStatusProjection.Available, state.status)
    }

    // 固定当前 Tab 能让每个用例只表达一种跨 Tab 竞争关系。
    private fun overview(
        sessions: List<AutomationSession> = emptyList(),
        autoBrowseState: AutoBrowseState = AutoBrowseState(),
        checkInState: SiteCheckInState = SiteCheckInState(),
    ) = AutomationMenuStateProjector.projectOverview("tab-current", sessions, autoBrowseState, checkInState)

    // 会话的步骤位置和 URL 不参与菜单判断，夹具仅提供领域模型要求的稳定值。
    private fun session(tabId: String, active: Boolean) = AutomationSession(
        tabId = tabId,
        active = active,
        ruleId = "rule-1",
        nextStepIndex = 0,
        currentUrl = "https://example.com",
        status = if (active) SessionStatus.RUNNING else SessionStatus.PAUSED,
        updatedAtEpochMs = 1L,
    )

    private fun autoBrowse(
        tabId: String,
        active: Boolean,
        queueSize: Int = 0,
        message: AutoBrowseMessage = AutoBrowseMessage.Idle,
    ) = AutoBrowseState(
        active = active,
        tabId = tabId,
        message = message,
        upcomingTopics = List(queueSize) { index -> AutoBrowseQueueItem("topic-$index", "主题 $index") },
        updatedAtEpochMs = 1L,
    )

    // active 必须由阶段派生，测试不构造与领域状态机矛盾的签到快照。
    private fun checkIn(tabId: String, active: Boolean) = SiteCheckInState(
        sourceTabId = tabId,
        phase = if (active) SiteCheckInPhase.EXECUTING else SiteCheckInPhase.OFF,
        updatedAtEpochMs = 1L,
    )

    // StructuredRule 只需要稳定身份；步骤和匹配信息不会参与菜单投影。
    private fun rule() = AutomationRule(
        id = "rule-1",
        name = "规则一",
        version = 1,
        enabled = true,
        sourceUrl = null,
        hostPattern = "example.com",
        intent = null,
        steps = emptyList(),
    )
}
