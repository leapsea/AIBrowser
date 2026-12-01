package com.leapsea.aibrowser.domain.adblock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CosmeticFilterEngineTest {
    private val engine = CosmeticFilterEngine(
        listOf(
            CompiledCosmeticFilterRule(
                pluginId = "org.test.cosmetic",
                ruleId = "promotion",
                topFrameHostSuffix = "nodeloc.com",
                selector = ".promotion-feed-item",
                priority = 100,
                sourceOrder = 0,
            ),
        ),
    )

    @Test
    fun `matches exact and subdomain HTTPS pages`() {
        assertEquals(
            listOf(".promotion-feed-item"),
            engine.stylesFor("https://www.nodeloc.com/t/topic/103904").single().selectors,
        )
        assertEquals(1, engine.stylesFor("https://nodeloc.com/latest").size)
    }

    @Test
    fun `fails open for lookalikes non HTTPS and credential URLs`() {
        assertTrue(engine.stylesFor("https://notnodeloc.com/t/topic/103904").isEmpty())
        assertTrue(engine.stylesFor("http://www.nodeloc.com/t/topic/103904").isEmpty())
        assertTrue(engine.stylesFor("https://user@www.nodeloc.com/t/topic/103904").isEmpty())
        assertTrue(engine.stylesFor(null).isEmpty())
    }

    @Test
    fun `generates only bounded hide CSS and scoped origins`() {
        val style = engine.allStyles().single()

        assertEquals(".promotion-feed-item { display: none !important; }", style.css)
        assertEquals(
            setOf("https://nodeloc.com", "https://*.nodeloc.com"),
            style.allowedOriginRules,
        )
    }
}
