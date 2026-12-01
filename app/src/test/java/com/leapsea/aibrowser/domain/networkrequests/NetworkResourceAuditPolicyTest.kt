package com.leapsea.aibrowser.domain.networkrequests

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 资源分类覆盖页面资源与 fetch/XHR，WebSocket 不进入 HTTP 记录。 */
class NetworkResourceAuditPolicyTest {
    // 策略测试只验证纯领域输入输出，不需要构造 Android WebResourceRequest。
    @Test
    fun `classifies document script style audio and playlist resources`() {
        // 主框架没有扩展名时仍应作为 HTML 文档审计。
        assertEquals(
            NetworkResourceType.DOCUMENT,
            NetworkResourceAuditPolicy.classify("https://site.test/topic/1", true, emptyMap()),
        )
        assertEquals(
            NetworkResourceType.SCRIPT,
            NetworkResourceAuditPolicy.classify("https://cdn.test/app.js", false, emptyMap()),
        )
        assertEquals(
            NetworkResourceType.STYLESHEET,
            NetworkResourceAuditPolicy.classify("https://cdn.test/app.css", false, emptyMap()),
        )
        assertEquals(
            NetworkResourceType.AUDIO,
            NetworkResourceAuditPolicy.classify("https://cdn.test/song.mp3", false, emptyMap()),
        )
        assertEquals(
            NetworkResourceType.PLAYLIST,
            // m3u8 保留独立类型，UI 可将其与视频合并筛选但只提供 URL 复制。
            NetworkResourceAuditPolicy.classify("https://cdn.test/live.m3u8", false, emptyMap()),
        )
    }

    @Test
    fun `classifies fetch as xhr, unknown paths as other and skips websocket`() {
        // Sec-Fetch-Dest=empty 优先于伪装扩展名：fetch/XHR 记录为接口请求。
        assertEquals(
            NetworkResourceType.XHR,
            NetworkResourceAuditPolicy.classify(
                "https://api.test/config.js",
                false,
                mapOf("Sec-Fetch-Dest" to "empty"),
            )
        )
        // 无法判断类型的请求仍需进入网络日志，只是归入“其他”。
        assertEquals(
            NetworkResourceType.OTHER,
            NetworkResourceAuditPolicy.classify("https://api.test/v1/list", false, emptyMap()),
        )
        assertNull(
            NetworkResourceAuditPolicy.classify(
                "https://socket.test/connect",
                false,
                mapOf("Sec-Fetch-Dest" to "websocket"),
            )
        )
    }
}
