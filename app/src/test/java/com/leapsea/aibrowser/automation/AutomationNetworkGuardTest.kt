package com.leapsea.aibrowser.automation

import com.leapsea.aibrowser.automation.autobrowse.AutoBrowseCoordinator
import com.leapsea.aibrowser.automation.checkin.GroupAutomationBoundary
import com.leapsea.aibrowser.automation.checkin.HoldingCheckInExecutor
import com.leapsea.aibrowser.automation.checkin.testSiteCheckInCoordinator
import com.leapsea.aibrowser.domain.automation.AutomationRepository
import com.leapsea.aibrowser.domain.automation.AutomationRule
import com.leapsea.aibrowser.domain.automation.RuleSubscription
import com.leapsea.aibrowser.domain.automation.SessionStatus
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseMessage
import com.leapsea.aibrowser.domain.checkin.SiteCheckInResult
import com.leapsea.aibrowser.domain.network.NetworkAvailability
import com.leapsea.aibrowser.domain.network.NetworkAvailabilityListener
import com.leapsea.aibrowser.domain.network.NetworkMonitor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationNetworkGuardTest {
    @Test
    fun `network loss stops rule and auto browse sessions`() {
        val monitor = FakeNetworkMonitor(NetworkAvailability.AVAILABLE)
        val repository = GuardAutomationRepository()
        val sessions = AutomationSessionCoordinator()
        val autoBrowse = AutoBrowseCoordinator()
        val checkIn = testSiteCheckInCoordinator(
            executor = HoldingCheckInExecutor(),
            networkAvailable = { monitor.availability == NetworkAvailability.AVAILABLE },
        )
        val guard = AutomationNetworkGuard(monitor, sessions, autoBrowse, checkIn)
        guard.start()
        sessions.start("tab-1", "rule-1", "https://example.com")
        autoBrowse.start("tab-2", "site", AutoBrowseMessage.WaitingForListReady)
        checkIn.request("group-1")

        monitor.emit(NetworkAvailability.UNAVAILABLE)

        assertFalse(guard.canStartAutomation())
        assertTrue(sessions.activeSessions().isEmpty())
        assertEquals(SessionStatus.PAUSED, sessions.currentSession("tab-1")?.status)
        assertEquals(
            AutomationNetworkGuard.NETWORK_UNAVAILABLE_MESSAGE,
            sessions.currentSession("tab-1")?.lastMessage,
        )
        assertFalse(autoBrowse.currentState().active)
        assertEquals(AutoBrowseMessage.NetworkUnavailable, autoBrowse.currentState().message)
        assertFalse(checkIn.currentState().active)
        assertEquals(SiteCheckInResult.NETWORK_UNAVAILABLE, checkIn.currentState().result)
    }

    @Test
    fun `network recovery never resumes stopped automation`() {
        val monitor = FakeNetworkMonitor(NetworkAvailability.AVAILABLE)
        val sessions = AutomationSessionCoordinator()
        val autoBrowse = AutoBrowseCoordinator()
        val checkIn = testSiteCheckInCoordinator(
            networkAvailable = { monitor.availability == NetworkAvailability.AVAILABLE },
        )
        val guard = AutomationNetworkGuard(monitor, sessions, autoBrowse, checkIn)
        guard.start()
        sessions.start("tab-1", "rule-1", "https://example.com")
        autoBrowse.start("tab-2", "site", AutoBrowseMessage.WaitingForListReady)
        checkIn.request("group-1")

        monitor.emit(NetworkAvailability.UNAVAILABLE)
        monitor.emit(NetworkAvailability.AVAILABLE)

        assertTrue(guard.canStartAutomation())
        assertTrue(sessions.activeSessions().isEmpty())
        assertFalse(autoBrowse.currentState().active)
        assertFalse(checkIn.currentState().active)
    }

    @Test
    fun `network loss removes pending check in before auto browse releases group`() {
        val monitor = FakeNetworkMonitor(NetworkAvailability.AVAILABLE)
        // AVAILABLE 初态保证请求先进入 pending，测试的零执行不是启动门提前拒绝造成的。
        val boundary = GroupAutomationBoundary()
        val executor = HoldingCheckInExecutor()
        // 显式共享 boundary，才能复现“签到 pending + 自动浏览持有 group”的真实顺序。
        val checkIn = testSiteCheckInCoordinator(
            executor = executor,
            boundary = boundary,
            networkAvailable = { monitor.availability == NetworkAvailability.AVAILABLE },
        )
        val autoBrowse = AutoBrowseCoordinator()
        // Fake monitor 同步发布事件，使断言直接观察 Guard 的调用次序而非线程调度。
        val guard = AutomationNetworkGuard(
            monitor,
            AutomationSessionCoordinator(),
            autoBrowse,
            checkIn,
        )
        guard.start()
        // 先占用不可中断段，确保签到提交后仍处于 PENDING_BOUNDARY。
        boundary.enterExclusiveSection("group-1", "auto-tab") {}
        autoBrowse.start("auto-tab", "site", AutoBrowseMessage.WaitingForListReady)
        // Coordinator 与自动浏览共享同一 group key，才能暴露 abandon 的同步启动风险。
        requireNotNull(checkIn.request("group-1"))
        // 请求此时尚未取得 Profile；断网处理必须让它保持零次执行。

        monitor.emit(NetworkAvailability.UNAVAILABLE)
        // Guard 应先从 boundary 删除 pending action，再调用 autoBrowse.stop。
        // 模拟 Engine.stopInternal 的后续 abandon；若 Guard 次序错误，这一步会启动签到。
        boundary.abandonExclusiveSection("group-1", "auto-tab")

        // 零次执行比最终 OFF 更严格：它证明断网期间没有发生短暂页面动作。
        assertEquals(0, executor.executeCount)
        // 仅断言 OFF 不足：错误顺序也可能先执行再立即取消，最终同样显示 OFF。
        // NETWORK_UNAVAILABLE 固定终态证明任务不是以 USER_CANCELLED 掩盖顺序错误。
        assertEquals(SiteCheckInResult.NETWORK_UNAVAILABLE, checkIn.currentState().result)
    }

    /**
     * 新进程创建的 Coordinator 本身没有可恢复会话；这里显式加入当前进程任务，
     * 用于验证离线 Guard 只会终止仍在内存中的任务，而不会依赖任何旧磁盘状态。
     * 网络恢复后不续跑的断言由上方 `network recovery never resumes stopped automation` 覆盖。
     */
    @Test
    fun `offline snapshot stops in memory work when guard starts`() {
        val monitor = FakeNetworkMonitor(NetworkAvailability.UNAVAILABLE)
        // 这不是冷启动恢复：任务在同一进程内刚创建，便于观察 Guard 的离线清理终态。
        val sessions = AutomationSessionCoordinator()
        sessions.start("tab-1", "rule-1", "https://example.com")
        val checkIn = testSiteCheckInCoordinator(
            networkAvailable = { monitor.availability == NetworkAvailability.AVAILABLE },
        )
        val guard = AutomationNetworkGuard(monitor, sessions, AutoBrowseCoordinator(), checkIn)

        // addListener 会立即投递离线快照，启动路径不能借此恢复或重新调度任何旧会话。
        guard.start()

        assertTrue(sessions.activeSessions().isEmpty())
        assertFalse(guard.canStartAutomation())
    }
}

private class FakeNetworkMonitor(
    initial: NetworkAvailability,
) : NetworkMonitor {
    private val listeners = linkedSetOf<NetworkAvailabilityListener>()
    override var availability: NetworkAvailability = initial
        private set

    override fun start() = Unit

    override fun addListener(listener: NetworkAvailabilityListener) {
        listeners += listener
        listener.onNetworkAvailabilityChanged(availability)
    }

    override fun removeListener(listener: NetworkAvailabilityListener) {
        listeners -= listener
    }

    fun emit(next: NetworkAvailability) {
        if (next == availability) return
        availability = next
        listeners.forEach { it.onNetworkAvailabilityChanged(next) }
    }
}

private class GuardAutomationRepository : AutomationRepository {
    override fun listRules(): List<AutomationRule> = emptyList()
    override fun findRule(id: String): AutomationRule? = null
    override fun findMatchingRule(url: String, intent: String?): AutomationRule? = null
    override fun setRuleEnabled(id: String, enabled: Boolean) = Unit
    override fun replaceRulesFromSource(sourceUrl: String, rules: List<AutomationRule>) = Unit
    override fun addSubscription(url: String, publicKeyPem: String): Long = 0
    override fun listSubscriptions(): List<RuleSubscription> = emptyList()
    override fun markSubscriptionSynced(id: Long, epochMs: Long) = Unit
}
