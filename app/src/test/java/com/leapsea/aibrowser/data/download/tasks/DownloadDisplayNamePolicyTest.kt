package com.leapsea.aibrowser.data.download.tasks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DownloadDisplayNamePolicyTest {
    @Test
    fun `normal Unicode name is preserved after trim`() {
        // 中文与 emoji 不属于格式控制，展示名应按 code point 安全保留。
        assertEquals("报告📄.pdf", DownloadDisplayNamePolicy.requireSafe(" 报告📄.pdf "))
    }

    @Test
    fun `bidi override isolate and control characters reject`() {
        // U+202E 可把伪装的可执行扩展名视觉反转；U+2066 属于 isolate 控制。
        listOf("photo\u202Egnp.exe", "safe\u2066.txt", "bad\nname").forEach { value ->
            assertThrows(IllegalArgumentException::class.java) { DownloadDisplayNamePolicy.requireSafe(value) }
        }
    }

    @Test
    fun `code point boundary is exact`() {
        // ASCII 每个 UTF-16 单元也是一个 code point，便于精确验证 512 边界。
        val exact = "a".repeat(DownloadDisplayNamePolicy.MAX_CODE_POINTS)
        assertEquals(exact, DownloadDisplayNamePolicy.requireSafe(exact))

        // 超出一个 code point 即拒绝，避免 Cursor 与列表测量承受无界名称。
        assertThrows(IllegalArgumentException::class.java) { DownloadDisplayNamePolicy.requireSafe(exact + "b") }
    }
}
