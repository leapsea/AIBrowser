package com.leapsea.aibrowser.domain.translation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 设置只拥有长期目标语言和网络约束，源语言必须留在网页运行态。 */
class TranslationSettingsTest {
    @Test
    fun `default target remains Chinese and model download is wifi only`() {
        val settings = TranslationSettings()

        // 源语言属于当前网页运行态，设置仓储只保存用户选择的目标语言。
        assertEquals("zh", settings.targetLanguageTag)
        assertTrue(settings.wifiOnlyModelDownload)
    }
}
