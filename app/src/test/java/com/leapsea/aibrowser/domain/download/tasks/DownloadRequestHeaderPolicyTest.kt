package com.leapsea.aibrowser.domain.download.tasks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DownloadRequestHeaderPolicyTest {
    @Test
    fun `cookie parameter replaces generic cookie case insensitively`() {
        // 专用 Cookie 参数是公开调用方的最终值，不能与通用 map 形成两个 Cookie 头。
        val result = DownloadRequestHeaderPolicy.normalize(
            cookie = "session=current",
            headers = mapOf("cookie" to "session=old", "User-Agent" to "webview"),
        )

        assertEquals("session=current", result["Cookie"])
        assertEquals(null, result["cookie"])
        assertEquals("webview", result["User-Agent"])
    }

    @Test
    fun `protocol headers and newline injection are rejected`() {
        // Range 由分片引擎控制，换行则可能产生第二个伪造 Header。
        assertThrows(IllegalArgumentException::class.java) {
            DownloadRequestHeaderPolicy.normalize(null, mapOf("Range" to "bytes=0-1"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            DownloadRequestHeaderPolicy.normalize(null, mapOf("X-Token" to "ok\r\nInjected: value"))
        }
    }

    @Test
    fun `cross origin keeps compatibility headers only`() {
        // 跨域跳转必须移除会话和自定义授权，但 User-Agent/Accept 可安全保留兼容性。
        val result = DownloadRequestHeaderPolicy.forRedirect(
            mapOf(
                "Cookie" to "secret",
                "Authorization" to "Bearer secret",
                "X-Api-Key" to "secret",
                "User-Agent" to "webview",
                "Accept" to "application/octet-stream",
            ),
            sameOrigin = false,
        )

        assertEquals(setOf("User-Agent", "Accept"), result.keys)
    }

    @Test
    fun `observed web request drops engine managed headers without rejecting task`() {
        // WebView/OkHttp 观测值天然含传输层头，容错入口应筛选而非整单失败。
        val result = DownloadRequestHeaderPolicy.normalizeObserved(
            mapOf(
                "Accept-Encoding" to "gzip",
                "Range" to "bytes=0-99",
                "Cookie" to "session=task-only",
                "User-Agent" to "webview",
                "X-Request-Token" to "one-shot",
            ),
        )

        assertEquals(
            // Cookie 与调用方自定义的一次性 Token 仍属于该任务，不会写入全局配置。
            mapOf(
                "Cookie" to "session=task-only",
                "User-Agent" to "webview",
                "X-Request-Token" to "one-shot",
            ),
            result,
        )
        // 两个引擎管理字段没有进入可持久化任务快照。
        assertEquals(false, result.containsKey("Accept-Encoding") || result.containsKey("Range"))
    }
}
