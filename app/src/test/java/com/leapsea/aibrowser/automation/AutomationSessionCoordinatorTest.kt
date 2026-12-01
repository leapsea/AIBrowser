package com.leapsea.aibrowser.automation

import com.leapsea.aibrowser.domain.automation.SessionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationSessionCoordinatorTest {
    // 测试只使用进程内协调器，不依赖 Android 生命周期或持久化状态。
    @Test
    fun keepsTabSessionsIndependent() {
        val coordinator = AutomationSessionCoordinator()
        coordinator.attachBrowser("tab-a")
        coordinator.attachBrowser("tab-b")

        coordinator.start("tab-a", "rule-a", "https://a.example")
        coordinator.start("tab-b", "rule-b", "https://b.example")
        coordinator.checkpoint("tab-a", 2, "https://a.example/next", "done")
        coordinator.pause("tab-a")

        assertFalse(coordinator.currentSession("tab-a")!!.active)
        assertEquals(2, coordinator.currentSession("tab-a")!!.nextStepIndex)
        assertTrue(coordinator.currentSession("tab-b")!!.active)
        assertEquals(SessionStatus.RUNNING, coordinator.currentSession("tab-b")!!.status)
    }

    @Test
    fun marksOnlyDetachedTabsAsWaiting() {
        val coordinator = AutomationSessionCoordinator()
        coordinator.attachBrowser("attached")
        coordinator.start("attached", "rule", "https://example.com")
        coordinator.start("detached", "rule", "https://example.com")

        coordinator.markWaitingForDetachedBrowsers()

        assertEquals(SessionStatus.RUNNING, coordinator.currentSession("attached")!!.status)
        assertEquals(SessionStatus.WAITING_FOR_BROWSER, coordinator.currentSession("detached")!!.status)
    }

    @Test
    fun pausesAllActiveTabs() {
        val coordinator = AutomationSessionCoordinator()
        coordinator.start("tab-a", "rule", "https://a.example")
        coordinator.start("tab-b", "rule", "https://b.example")

        coordinator.pauseAll()

        assertTrue(coordinator.activeSessions().isEmpty())
        assertEquals(SessionStatus.PAUSED, coordinator.currentSession("tab-a")!!.status)
        assertEquals(SessionStatus.PAUSED, coordinator.currentSession("tab-b")!!.status)
    }

    /**
     * 新协调器代表应用进程被重新创建；会话只允许在原协调器所属进程中存活。
     */
    @Test
    fun doesNotRestoreSessionInNewCoordinator() {
        AutomationSessionCoordinator().start("tab-a", "rule", "https://example.com")

        // 不提供导入或恢复入口，确保旧网页上下文和执行步骤不会进入新进程。
        val recreated = AutomationSessionCoordinator()

        assertTrue(recreated.activeSessions().isEmpty())
        assertEquals(null, recreated.currentSession("tab-a"))
    }

}
