package com.leapsea.aibrowser.domain.translation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 验证网页声明或 ML Kit 结果只会落入 Translate 实际支持的基础语种。 */
class PageLanguageResolutionPolicyTest {
    private val supported = setOf("da", "en", "zh")

    @Test
    fun `regional and script tags normalize to downloaded model tags`() {
        // 模型按基础语种管理，页面常见的区域和脚本后缀不能产生重复下载项。
        assertEquals("da", PageLanguageResolutionPolicy.normalizeSupportedTag("da-DK", supported))
        assertEquals("zh", PageLanguageResolutionPolicy.normalizeSupportedTag("zh_Hans", supported))
    }

    @Test
    fun `undetermined blank and unsupported results are rejected`() {
        // 无法确认的源语言必须停止翻译，不能回退成英语并误译当前网页。
        assertNull(PageLanguageResolutionPolicy.normalizeSupportedTag("und", supported))
        assertNull(PageLanguageResolutionPolicy.normalizeSupportedTag("", supported))
        assertNull(PageLanguageResolutionPolicy.normalizeSupportedTag("fr", supported))
    }
}
