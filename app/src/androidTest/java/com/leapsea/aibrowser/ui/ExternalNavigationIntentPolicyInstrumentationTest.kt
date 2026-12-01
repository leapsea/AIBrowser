package com.leapsea.aibrowser.ui

import android.content.Intent
import com.leapsea.aibrowser.ui.browser.ExternalNavigationIntentPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalNavigationIntentPolicyInstrumentationTest {
    @Test
    fun sanitizesIntentUrlToImplicitDialIntent() {
        val result = ExternalNavigationIntentPolicy.parse(
            "intent://10086#Intent;scheme=tel;package=com.example.injected;action=android.intent.action.CALL;end",
        )

        requireNotNull(result)
        assertEquals("tel", result.scheme)
        assertEquals(Intent.ACTION_DIAL, result.intent.action)
        assertNull(result.intent.component)
        assertNull(result.intent.`package`)
        assertTrue(result.intent.extras == null)
    }

    @Test
    fun rejectsIntentFallbackAndExplicitComponent() {
        assertNull(
            ExternalNavigationIntentPolicy.parse(
                "intent://example.test#Intent;scheme=mailto;S.browser_fallback_url=https%3A%2F%2Fevil.test;end",
            ),
        )
        assertNull(
            ExternalNavigationIntentPolicy.parse(
                "intent://10086#Intent;scheme=tel;component=com.example/.Injected;end",
            ),
        )
    }
}
