package com.leapsea.aibrowser.ui.tabs

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryResetTrackerTest {
    @Test
    fun `only consumes reset marker after the expected home navigation finishes`() {
        val tracker = HistoryResetTracker()
        tracker.markPending("tab-a", HOME_URL)

        assertFalse(tracker.consumeAfterHomeFinished("tab-a"))
        tracker.markHomeNavigationStarted("tab-a", "https://example.com/old")
        assertFalse(tracker.consumeAfterHomeFinished("tab-a"))

        tracker.markHomeNavigationStarted("tab-a", HOME_URL)
        assertTrue(tracker.consumeAfterHomeFinished("tab-a"))
        assertFalse(tracker.consumeAfterHomeFinished("tab-a"))
    }

    @Test
    fun `configured home redirect still consumes marker after its started navigation finishes`() {
        val tracker = HistoryResetTracker()
        tracker.markPending("tab-a", HOME_URL)

        tracker.markHomeNavigationStarted("tab-a", HOME_URL)

        assertTrue(tracker.consumeAfterHomeFinished("tab-a"))
    }

    @Test
    fun `removing a tab prevents a late completion from clearing a reused view`() {
        val tracker = HistoryResetTracker()
        tracker.markPending("tab-a", HOME_URL)
        tracker.remove("tab-a")

        assertFalse(tracker.consumeAfterHomeFinished("tab-a"))
    }

    private companion object {
        const val HOME_URL = "https://appassets.androidplatform.net/assets/home/index.html"
    }
}
