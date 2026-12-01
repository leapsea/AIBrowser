package com.leapsea.aibrowser.domain.adblock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 订阅策略：URL 规范化、稳定 ID、过期判断、失败退避与 abp:subscribe 链接。 */
class AdBlockSubscriptionPolicyTest {
    @Test
    fun `presets are https and include recommended lists`() {
        assertTrue(AdBlockSubscriptionPresets.all.all { it.url.startsWith("https://") })
        assertTrue(AdBlockSubscriptionPresets.all.any { it.recommended && it.name == "EasyList" })
        assertEquals(AdBlockSubscriptionPresets.all.size, AdBlockSubscriptionPresets.all.map { it.id }.distinct().size)
    }

    @Test
    fun `canonical URL removes fragment default port and redundant path segments`() {
        assertEquals(
            "https://easylist.to/easylist/easylist.txt?x=1",
            AdBlockSubscriptionPolicy.normalizeUrl(" https://EasyList.to:443/easylist/./sub/../easylist.txt?x=1#top "),
        )
        assertThrows(IllegalArgumentException::class.java) {
            AdBlockSubscriptionPolicy.normalizeUrl("http://easylist.to/easylist/easylist.txt")
        }
    }

    @Test
    fun `id is stable safe and derived from canonical url`() {
        val first = AdBlockSubscriptionPolicy.idFor("https://EasyList.to/easylist/easylist.txt")
        val second = AdBlockSubscriptionPolicy.idFor("https://easylist.to:443/easylist/easylist.txt#x")
        assertEquals(first, second)
        assertTrue(first.matches(Regex("[a-z0-9-]{1,64}")))
    }

    @Test
    fun `stale uses list expiry clamped and backs off after failures`() {
        val hour = 3_600_000L
        val base = AdBlockSubscription("id", "n", "https://a.test/l.txt", enabled = true)
        assertTrue(AdBlockSubscriptionPolicy.isStale(base, 0L))
        val fresh = base.copy(lastSuccessfulUpdateEpochMs = 0L, expiresHours = 1)
        // 1 小时会被提升到 12 小时下限。
        assertFalse(AdBlockSubscriptionPolicy.isStale(fresh, 11 * hour))
        assertTrue(AdBlockSubscriptionPolicy.isStale(fresh, 12 * hour))
        val failed = base.copy(lastAttemptEpochMs = 10 * hour, lastError = AdBlockSubscriptionError.NETWORK)
        assertFalse(AdBlockSubscriptionPolicy.isStale(failed, 12 * hour))
        assertTrue(AdBlockSubscriptionPolicy.isStale(failed, 17 * hour))
    }

    @Test
    fun `parses abp subscribe links`() {
        val link = AdBlockSubscriptionPolicy.parseSubscribeLink(
            "abp:subscribe?location=https%3A%2F%2Feasylist.to%2Feasylist%2Feasylist.txt&title=EasyList",
        )
        assertEquals(AdBlockSubscribeLink("https://easylist.to/easylist/easylist.txt", "EasyList"), link)
        assertNull(AdBlockSubscriptionPolicy.parseSubscribeLink("abp:subscribe?location=http%3A%2F%2Fa.test%2Fl.txt"))
        assertNull(AdBlockSubscriptionPolicy.parseSubscribeLink("https://easylist.to/"))
    }
}
