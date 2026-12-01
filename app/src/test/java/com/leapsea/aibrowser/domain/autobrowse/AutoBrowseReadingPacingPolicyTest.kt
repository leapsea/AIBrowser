package com.leapsea.aibrowser.domain.autobrowse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoBrowseReadingPacingPolicyTest {
    @Test
    fun `topic reading window uses configured range instead of a fixed server cap`() {
        val lowerPolicy = AutoBrowseReadingPacingPolicy { from, _ -> from }
        val upperPolicy = AutoBrowseReadingPacingPolicy { _, until -> until - 1L }

        assertEquals(210_000L, lowerPolicy.topicReadingWindowMs(timing()))
        assertEquals(330_000L, upperPolicy.topicReadingWindowMs(timing()))
        assertTrue(upperPolicy.topicReadingWindowMs(timing()) < 360_000L)
    }

    @Test
    fun `scroll cadence stays in range and never lands on an integer second`() {
        val lowerPolicy = AutoBrowseReadingPacingPolicy { from, _ -> from + 500L }
        val upperPolicy = AutoBrowseReadingPacingPolicy { _, until -> until - 1L }

        val lowerDelay = lowerPolicy.nextScrollDelayMs(timing())
        val upperDelay = upperPolicy.nextScrollDelayMs(timing())

        assertEquals(10_137L, lowerDelay)
        assertEquals(17_863L, upperDelay)
        assertTrue(lowerDelay in 9_500L..18_000L)
        assertTrue(upperDelay in 9_500L..18_000L)
        assertNotEquals(0L, lowerDelay % 1_000L)
        assertNotEquals(0L, upperDelay % 1_000L)
    }

    private fun timing() = AutoBrowseTiming(
        totalDwellTimeMs = 270_000L,
        dwellTimeJitterMs = 60_000L,
        scrollIntervalMs = 13_750L,
        scrollIntervalJitterMs = 4_250L,
        scrollViewportRatio = 0.58,
        listReloadIntervalMs = 300_000L,
        listReadyDelayMs = 2_500L,
        topicReadyDelayMs = 2_200L,
        restrictedExitDelayMs = 800L,
        maxCandidates = 40,
        maxTopicsPerCycle = 12,
    )
}
