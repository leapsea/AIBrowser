package com.leapsea.aibrowser.domain.translation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 下载中状态的说明与兜底超时：慢速网络不能被误判为失败。 */
class TranslationModelDownloadPolicyTest {
    @Test
    fun `wifi only download on metered network waits for wifi`() {
        assertEquals(
            TranslationModelDownloadPhase.WAITING_FOR_WIFI,
            TranslationModelDownloadPolicy.phase(wifiOnly = true, onUnmeteredNetwork = false),
        )
    }

    @Test
    fun `download proceeds when allowed on the current network`() {
        // 仅 Wi-Fi 且已连 Wi-Fi，或允许移动数据时，都视为正在下载。
        assertEquals(TranslationModelDownloadPhase.DOWNLOADING, TranslationModelDownloadPolicy.phase(true, true))
        assertEquals(TranslationModelDownloadPhase.DOWNLOADING, TranslationModelDownloadPolicy.phase(false, false))
    }

    @Test
    fun `stall timeout leaves room for slow networks`() {
        // 约 30 MB 的模型在 50 KB/s 下需要约 10 分钟，兜底超时必须明显长于此。
        assertTrue(TranslationModelDownloadPolicy.STALLED_DOWNLOAD_TIMEOUT_MS >= 15 * 60 * 1000L)
    }
}
