package com.leapsea.aibrowser.domain.download

import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadThreadPolicyTest {
    @Test
    fun `only one through eight parallel connections are accepted`() {
        assertEquals(1, DownloadThreadPolicy.requireValid(1))
        assertEquals(8, DownloadThreadPolicy.requireValid(8))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects unsafe connection count`() {
        DownloadThreadPolicy.requireValid(9)
    }

    @Test
    fun `simultaneous download cap is independently bounded`() {
        assertEquals(1, DownloadConcurrencyPolicy.requireValid(1))
        assertEquals(4, DownloadConcurrencyPolicy.requireValid(4))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects unsafe simultaneous download count`() {
        DownloadConcurrencyPolicy.requireValid(5)
    }
}
