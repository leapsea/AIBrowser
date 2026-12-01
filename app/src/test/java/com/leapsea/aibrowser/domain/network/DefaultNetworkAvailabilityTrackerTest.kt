package com.leapsea.aibrowser.domain.network

import org.junit.Assert.assertEquals
import org.junit.Test

class DefaultNetworkAvailabilityTrackerTest {
    @Test
    fun `requires internet and validated capabilities`() {
        val events = mutableListOf<NetworkAvailability>()
        val tracker = DefaultNetworkAvailabilityTracker<String>(events::add)

        tracker.initialize("wifi", hasInternet = true, validated = false)
        tracker.onCapabilitiesChanged("wifi", hasInternet = true, validated = true)
        tracker.onCapabilitiesChanged("wifi", hasInternet = false, validated = true)

        assertEquals(
            listOf(
                NetworkAvailability.UNAVAILABLE,
                NetworkAvailability.AVAILABLE,
                NetworkAvailability.UNAVAILABLE,
            ),
            events,
        )
    }

    @Test
    fun `waits for capabilities during default network handover`() {
        val events = mutableListOf<NetworkAvailability>()
        val tracker = DefaultNetworkAvailabilityTracker<String>(events::add)
        tracker.initialize("wifi", hasInternet = true, validated = true)

        tracker.onAvailable("cellular")
        tracker.onLost("wifi")
        tracker.onCapabilitiesChanged("cellular", hasInternet = true, validated = true)

        assertEquals(listOf(NetworkAvailability.AVAILABLE), events)
    }

    @Test
    fun `blocked and lost current networks become unavailable`() {
        val events = mutableListOf<NetworkAvailability>()
        val tracker = DefaultNetworkAvailabilityTracker<String>(events::add)
        tracker.initialize("vpn", hasInternet = true, validated = true)

        tracker.onBlockedStatusChanged("vpn", true)
        tracker.onBlockedStatusChanged("vpn", false)
        tracker.onLost("vpn")
        tracker.onLost("vpn")

        assertEquals(
            listOf(
                NetworkAvailability.AVAILABLE,
                NetworkAvailability.UNAVAILABLE,
                NetworkAvailability.AVAILABLE,
                NetworkAvailability.UNAVAILABLE,
            ),
            events,
        )
    }
}
