package com.leapsea.aibrowser.domain.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationPermissionGateTest {
    private val action = PendingAutomationAction.StartNodeLocAutoBrowse("tab-1")

    @Test
    fun `permission is bypassed when it is not required`() {
        val result = NotificationPermissionGate().submit(action, notificationPermissionRequired = false)

        assertEquals(NotificationPermissionGate.Submission.Execute(action), result)
    }

    @Test
    fun `only one request is pending and granted action executes once`() {
        val gate = NotificationPermissionGate()

        assertEquals(
            NotificationPermissionGate.Submission.RequestPermission,
            gate.submit(action, notificationPermissionRequired = true),
        )
        assertEquals(
            NotificationPermissionGate.Submission.AlreadyAwaitingPermission,
            gate.submit(action, notificationPermissionRequired = true),
        )
        assertEquals(NotificationPermissionGate.Completion.Execute(action), gate.complete(granted = true))
        assertEquals(NotificationPermissionGate.Completion.NoPendingAction, gate.complete(granted = true))
    }

    @Test
    fun `denial clears pending action without executing it`() {
        val gate = NotificationPermissionGate()
        gate.submit(action, notificationPermissionRequired = true)

        assertEquals(NotificationPermissionGate.Completion.Denied(action), gate.complete(granted = false))
        assertTrue(!gate.isAwaiting(action))
    }

    @Test
    fun `turning off pending action cancels it`() {
        val gate = NotificationPermissionGate()
        gate.submit(action, notificationPermissionRequired = true)

        gate.cancel(action)

        assertEquals(NotificationPermissionGate.Completion.NoPendingAction, gate.complete(granted = true))
    }
}
