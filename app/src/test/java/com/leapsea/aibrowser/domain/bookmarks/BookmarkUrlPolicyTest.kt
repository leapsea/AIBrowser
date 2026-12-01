package com.leapsea.aibrowser.domain.bookmarks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * URL 策略测试锁定“仅验证与 trim，不替用户重写”的存储语义。
 * 这是 Repository 绕过 Codec 时的安全回归契约，不依赖 Android 运行时。
 */
class BookmarkUrlPolicyTest {
    @Test
    fun `accepts absolute http and https while preserving trimmed input`() {
        // 仅首尾空白被移除，协议大小写、主机文本和百分号转义不被标准化。
        assertEquals(
            "HTTPS://Example.COM/a%2Fb?q=One",
            BookmarkUrlPolicy.normalize("  HTTPS://Example.COM/a%2Fb?q=One  "),
        )
        // HTTP 与 HTTPS 共享同一校验路径，但返回值仍保留输入协议文本。
        assertEquals("http://example.test", BookmarkUrlPolicy.normalize("http://example.test"))
    }

    @Test
    fun `rejects relative unsupported hostless and malformed urls`() {
        val rejected = listOf(
            "example.test/path",
            "/relative/path",
            "ftp://example.test/file",
            "file:///tmp/bookmark",
            "javascript:alert(1)",
            "https:///missing-host",
            "https://[broken",
        )

        // 表驱动用例覆盖绝对性、协议白名单、host 和 URI 解析四个独立拒绝边界。
        // 每个非空输入都必须返回 null，不允许策略通过补协议或改写成另一个 URL。
        rejected.forEach { raw -> assertNull(raw, BookmarkUrlPolicy.normalize(raw)) }
    }

    @Test
    fun `rejects raw user info and ascii controls`() {
        // userInfo 即使不包含密码也会混淆 @ 前后的可信主机视觉语义。
        assertNull(BookmarkUrlPolicy.normalize("https://trusted.test@evil.test/path"))
        assertNull(BookmarkUrlPolicy.normalize("https://user:secret@example.test/path"))
        // 内部换行和 DEL 不能通过 trim 消除，必须在进入 URI 与 SQLite 前拒绝。
        assertNull(BookmarkUrlPolicy.normalize("https://example.test/line\nbreak"))
        assertNull(BookmarkUrlPolicy.normalize("https://example.test/del\u007Fchar"))
    }
}
