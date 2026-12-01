package com.leapsea.aibrowser.domain.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserViewIntentPolicyTest {
    @Test
    fun `accepts valid http and https view intents`() {
        assertEquals(
            "https://example.com/path?q=1#result",
            BrowserViewIntentPolicy.resolve(
                BrowserViewIntentPolicy.ACTION_VIEW,
                "https://example.com/path?q=1#result",
                launchedFromHistory = false,
            ),
        )
        assertEquals(
            "http://example.com/",
            BrowserViewIntentPolicy.resolve(
                BrowserViewIntentPolicy.ACTION_VIEW,
                "http://example.com/",
                launchedFromHistory = false,
            ),
        )
    }

    @Test
    fun `rejects non web malformed credential and non view inputs`() {
        listOf(
            "javascript:alert(1)",
            "file:///sdcard/private.txt",
            "content://contacts/1",
            "https:///missing-host",
            "https://user:password@example.com/private",
        ).forEach { url ->
            assertNull(BrowserViewIntentPolicy.resolve(BrowserViewIntentPolicy.ACTION_VIEW, url, false))
        }
        assertNull(BrowserViewIntentPolicy.resolve("android.intent.action.SEND", "https://example.com", false))
        assertNull(BrowserViewIntentPolicy.resolve(BrowserViewIntentPolicy.ACTION_VIEW, null, false))
    }

    @Test
    fun `does not reopen stale view intent restored from recents`() {
        assertNull(
            BrowserViewIntentPolicy.resolve(
                BrowserViewIntentPolicy.ACTION_VIEW,
                "https://example.com/from-history",
                launchedFromHistory = true,
            ),
        )
    }
}
