package com.leapsea.aibrowser.domain.useragent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UserAgentPolicyTest {
    private val systemMobile =
        "Mozilla/5.0 (Linux; Android 16; sdk_gphone64_arm64 Build/TEST; wv) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 " +
            "Chrome/139.0.0.0 Mobile Safari/537.36"

    @Test
    fun `blank overrides preserve system mobile ua`() {
        val settings = UserAgentPolicy.settings("  ", "")

        assertNull(settings.mobileOverride)
        assertNull(settings.desktopOverride)
        assertEquals(systemMobile, UserAgentPolicy.resolve(systemMobile, settings, false))
    }

    @Test
    fun `desktop ua is derived without freezing the webview chrome version`() {
        val desktop = UserAgentPolicy.resolve(
            systemDefault = systemMobile,
            settings = UserAgentSettings(),
            desktopMode = true,
        )

        assertTrue(desktop.contains("(X11; Linux x86_64)"))
        assertTrue(desktop.contains("Chrome/139.0.0.0"))
        assertFalse(desktop.contains("Android"))
        assertFalse(desktop.contains("Version/4.0"))
        assertFalse(desktop.contains(" Mobile"))
        assertFalse(desktop.contains("; wv"))
    }

    @Test
    fun `explicit mobile and desktop overrides are selected exactly`() {
        val settings = UserAgentPolicy.settings("MobileCustom/1.0", "DesktopCustom/2.0")

        assertEquals("MobileCustom/1.0", UserAgentPolicy.resolve(systemMobile, settings, false))
        assertEquals("DesktopCustom/2.0", UserAgentPolicy.resolve(systemMobile, settings, true))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `header control characters are rejected`() {
        UserAgentPolicy.settings("Mozilla/5.0\nInjected: value", "")
    }
}
