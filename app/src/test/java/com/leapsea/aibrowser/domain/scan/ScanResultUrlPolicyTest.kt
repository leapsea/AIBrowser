package com.leapsea.aibrowser.domain.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 只有可直接加载的网页地址才显示新 Tab 操作。
 * 普通文本仍留在结果页供复制，不能被地址栏补全策略误判为 URL。
 */
class ScanResultUrlPolicyTest {
    @Test
    fun `accepts explicit http URLs through browser navigation policy`() {
        assertEquals("https://example.com/path", ScanResultUrlPolicy.openableUrl(" https://example.com/path "))
        assertEquals("http://example.com/", ScanResultUrlPolicy.openableUrl("http://example.com"))
    }

    @Test
    fun `rejects plain text unsafe schemes and credentials`() {
        listOf("hello", "example.com", "javascript:alert(1)", "file:///sdcard/a", "https://u:p@example.com")
            .forEach { assertNull(ScanResultUrlPolicy.openableUrl(it)) }
    }
}
