package com.leapsea.aibrowser.domain.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class LatestExternalNavigationCoordinatorTest {
    @Test
    fun `latest request replaces earlier request for the same handler`() {
        val coordinator = LatestExternalNavigationCoordinator()
        val first = coordinator.submit(request("tab-a", "app-b", "mailto:first@example.test"))
        val latest = coordinator.submit(request("tab-a", "app-b", "mailto:latest@example.test"))

        assertNull(coordinator.confirm(first.token))
        assertEquals(latest.request, coordinator.confirm(latest.token))
    }

    @Test
    fun `latest request replaces earlier request for a different handler too`() {
        val coordinator = LatestExternalNavigationCoordinator()
        val first = coordinator.submit(request("tab-a", "dialer", "tel:10086"))
        val latest = coordinator.submit(request("tab-b", "maps", "geo:1,2"))

        assertFalse(coordinator.cancel(first.token))
        assertEquals(latest, coordinator.current())
        assertEquals(latest.request, coordinator.confirm(latest.token))
    }

    @Test
    fun `tab close cancels only its pending request`() {
        val coordinator = LatestExternalNavigationCoordinator()
        val prompt = coordinator.submit(request("tab-a", "mail", "mailto:user@example.test"))

        assertFalse(coordinator.cancelForTab("tab-b"))
        assertEquals(prompt, coordinator.current())
        assertEquals(true, coordinator.cancelForTab("tab-a"))
        assertNull(coordinator.confirm(prompt.token))
    }

    private fun request(tabId: String, handler: String, destination: String) = ExternalNavigationRequest(
        sourceTabId = tabId,
        scheme = destination.substringBefore(':'),
        destination = destination,
        handlerKey = handler,
        handlerLabel = handler,
    )
}
