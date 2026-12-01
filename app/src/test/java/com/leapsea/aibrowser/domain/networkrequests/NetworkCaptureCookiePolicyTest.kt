package com.leapsea.aibrowser.domain.networkrequests

import org.junit.Assert.assertEquals
import org.junit.Test

/** 记录响应模式下的 Cookie 范围必须与 Chromium 默认语义一致，不能多发凭据。 */
class NetworkCaptureCookiePolicyTest {
    @Test
    fun `fetch site header wins over host comparison`() {
        // Chromium 判定为跨站时，即使主机看起来同站也不携带 Cookie。
        assertEquals(
            NetworkCaptureCookieScope.NONE,
            NetworkCaptureCookiePolicy.scope(false, "cdn.example.com", "www.example.com", mapOf("Sec-Fetch-Site" to "cross-site")),
        )
        assertEquals(
            NetworkCaptureCookieScope.FIRST_PARTY,
            NetworkCaptureCookiePolicy.scope(false, "api.other.com", "www.example.com", mapOf("sec-fetch-site" to "same-origin")),
        )
    }

    @Test
    fun `falls back to registrable domain for subresources`() {
        assertEquals(
            NetworkCaptureCookieScope.FIRST_PARTY,
            NetworkCaptureCookiePolicy.scope(false, "img.example.com.cn", "www.example.com.cn", emptyMap()),
        )
        assertEquals(
            NetworkCaptureCookieScope.NONE,
            NetworkCaptureCookiePolicy.scope(false, "tracker.test", "www.example.com", emptyMap()),
        )
    }

    @Test
    fun `cross site or unknown top level navigation is handed back to chromium`() {
        // 顶层导航无法区分 SameSite=Strict，只有明确的用户直达或同站导航才接管。
        assertEquals(
            NetworkCaptureCookieScope.FIRST_PARTY,
            NetworkCaptureCookiePolicy.scope(true, "www.example.com", null, mapOf("Sec-Fetch-Site" to "none")),
        )
        assertEquals(
            NetworkCaptureCookieScope.SKIP,
            NetworkCaptureCookiePolicy.scope(true, "www.example.com", "www.other.com", mapOf("Sec-Fetch-Site" to "cross-site")),
        )
        assertEquals(
            NetworkCaptureCookieScope.SKIP,
            NetworkCaptureCookiePolicy.scope(true, "www.example.com", "www.example.com", emptyMap()),
        )
    }
}
