package com.leapsea.aibrowser.data.adblock

import com.leapsea.aibrowser.domain.adblock.CosmeticFilterStyle
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CosmeticFilterScriptFactoryTest {
    private val style = CosmeticFilterStyle(
        id = "aibrowser-cosmetic-nodeloc-com",
        topFrameHostSuffix = "nodeloc.com",
        selectors = listOf(".promotion-mobile-ads", ".promotion-nested-ad"),
    )

    @Test
    fun `install script owns behavior and embeds only validated selectors as data`() {
        val script = CosmeticFilterScriptFactory.install(style)

        assertTrue(script.contains("const selectors = [\".promotion-mobile-ads\",\".promotion-nested-ad\"]"))
        assertTrue(script.contains("new MutationObserver"))
        assertTrue(script.contains("element.hidden = true"))
        assertFalse(script.contains("eval("))
        assertFalse(script.contains("new Function"))
    }

    @Test
    fun `remove script disconnects observer and restores prior element state`() {
        val script = CosmeticFilterScriptFactory.remove(style)

        assertTrue(script.contains("observer.disconnect()"))
        assertTrue(script.contains("element.style.removeProperty('display')"))
        assertTrue(script.contains("element.removeAttribute('hidden')"))
    }
}
