package com.leapsea.aibrowser.domain.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 使用记录型端口验证权限与网络时序，不引入 Activity、WebView 或前台服务。
 * 事件顺序是产品反馈契约：先提示再请权限，拒绝或重复提交后恢复状态投影。
 */
class AutomationLaunchCoordinatorTest {
    @Test
    fun `action executes immediately when permission and network are available`() {
        val fixture = Fixture(permissionRequired = false, networkAvailable = true)
        val action = PendingAutomationAction.StartStructuredRule("tab-1", "rule-1")

        fixture.coordinator.submit(action)

        assertEquals(listOf("rule:tab-1:rule-1"), fixture.events)
    }

    @Test
    fun `check in shows pending feedback before requesting permission`() {
        val fixture = Fixture(permissionRequired = true, networkAvailable = true)
        val action = PendingAutomationAction.StartNodeLocCheckIn("tab-1", "group-1", "https://www.nodeloc.com/")

        fixture.coordinator.submit(action)

        assertEquals(listOf("feedback:pending", "permission", "invalidate"), fixture.events)
        assertEquals(action, fixture.coordinator.pendingActionForTab("tab-1"))
    }

    @Test
    fun `granted permission rechecks network before starting original action`() {
        // 权限面板可能停留较久，提交时的联网状态不能作为回调时的启动依据。
        val fixture = Fixture(permissionRequired = true, networkAvailable = true)
        fixture.coordinator.submit(PendingAutomationAction.StartNodeLocAutoBrowse("tab-1"))
        fixture.events.clear()
        fixture.networkAvailable = false

        fixture.coordinator.onNotificationPermissionResult(granted = true)

        assertEquals(listOf("feedback:network:false", "invalidate"), fixture.events)
    }

    @Test
    fun `check in network failure keeps its long feedback channel without generic refresh`() {
        // 签到等待态由长反馈持有，额外刷新会把它提前覆盖为普通菜单状态。
        val fixture = Fixture(permissionRequired = false, networkAvailable = false)

        fixture.coordinator.submit(
            PendingAutomationAction.StartNodeLocCheckIn("tab-1", "group-1", "https://www.nodeloc.com/"),
        )

        assertEquals(listOf("feedback:network:true"), fixture.events)
    }

    @Test
    fun `denial reports the owning action type and invalidates state`() {
        val fixture = Fixture(permissionRequired = true, networkAvailable = true)
        fixture.coordinator.submit(PendingAutomationAction.StartNodeLocAutoBrowse("tab-1"))
        fixture.events.clear()

        fixture.coordinator.onNotificationPermissionResult(granted = false)

        assertEquals(listOf("feedback:denied:false", "invalidate"), fixture.events)
    }

    @Test
    fun `late callback clears check in feedback and cannot execute cancelled action`() {
        // 用户在系统权限面板外关闭功能后，迟到的允许结果不能复活已撤销动作。
        val fixture = Fixture(permissionRequired = true, networkAvailable = true)
        val action = PendingAutomationAction.StartNodeLocCheckIn("tab-1", "group-1", "https://www.nodeloc.com/")
        fixture.coordinator.submit(action)
        fixture.coordinator.cancel(action)
        fixture.events.clear()

        fixture.coordinator.onNotificationPermissionResult(granted = true)

        assertEquals(listOf("feedback:clear", "invalidate"), fixture.events)
    }

    @Test
    fun `second permission request never replaces the first action`() {
        // 单槽位模型保护先到意图，避免授权结果被错误分派给另一个 Tab。
        val fixture = Fixture(permissionRequired = true, networkAvailable = true)
        fixture.coordinator.submit(PendingAutomationAction.StartNodeLocAutoBrowse("tab-1"))
        fixture.events.clear()

        fixture.coordinator.submit(PendingAutomationAction.StartStructuredRule("tab-2", "rule-2"))
        fixture.coordinator.onNotificationPermissionResult(granted = true)

        assertEquals(listOf("invalidate", "auto:tab-1"), fixture.events)
        assertTrue(fixture.coordinator.pendingActionForTab("tab-2") == null)
    }

    /** 端口只记录可观测顺序，不在测试夹具内重复任何协调规则。 */
    private class Fixture(
        permissionRequired: Boolean,
        networkAvailable: Boolean,
    ) {
        private var permissionRequired = permissionRequired
        var networkAvailable = networkAvailable
        val events = mutableListOf<String>()
        val coordinator = AutomationLaunchCoordinator(
            notificationPermissionRequired = { permissionRequired },
            networkAvailable = { this.networkAvailable },
            requestNotificationPermission = { events += "permission" },
            startNodeLocAutoBrowse = { tabId -> events += "auto:$tabId" },
            startStructuredRule = { tabId, ruleId -> events += "rule:$tabId:$ruleId" },
            startNodeLocCheckIn = { action -> events += "check-in:${action.tabId}" },
            onFeedback = { feedback -> events += "feedback:${feedback.key()}" },
            onStateInvalidated = { events += "invalidate" },
        )

        private fun AutomationLaunchFeedback.key(): String = when (this) {
            AutomationLaunchFeedback.CheckInPermissionPending -> "pending"
            is AutomationLaunchFeedback.NotificationPermissionDenied -> "denied:$checkIn"
            is AutomationLaunchFeedback.NetworkUnavailable -> "network:$checkIn"
            AutomationLaunchFeedback.ClearCheckInPermissionFeedback -> "clear"
        }
    }
}
