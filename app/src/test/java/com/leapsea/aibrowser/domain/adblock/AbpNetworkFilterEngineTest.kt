package com.leapsea.aibrowser.domain.adblock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 订阅网络引擎：锚点、通配、分隔符、例外、important、类型、第三方与页面级放行。 */
class AbpNetworkFilterEngineTest {
    private fun engine(vararg lines: String) =
        AbpNetworkFilterEngine(lines.mapNotNull { AbpFilterParser.parseLine(it) as? AbpNetworkRule })

    private fun request(
        url: String,
        top: String = "news.example",
        type: Int = AbpResourceType.SCRIPT,
        topUrl: String? = "https://$top/story",
    ): AbpRequest {
        val host = url.substringAfter("://").substringBefore('/').substringBefore(':')
        return AbpRequest(url, host, top, type, topUrl)
    }

    @Test
    fun `host anchor matches domain and subdomains only`() {
        val engine = engine("||ads.example^")
        assertTrue(engine.evaluate(request("https://ads.example/x.js")) is AbpDecision.Block)
        assertTrue(engine.evaluate(request("https://cdn.ads.example:8443/x.js")) is AbpDecision.Block)
        assertEquals(AbpDecision.None, engine.evaluate(request("https://badads.example/x.js")))
    }

    @Test
    fun `generic patterns use wildcards separators and anchors`() {
        val engine = engine("/banner/*/ad.", "|https://exact.example/a.js|", "-ad-slot^")
        assertTrue(engine.evaluate(request("https://cdn.test/banner/300x250/ad.png")) is AbpDecision.Block)
        assertTrue(engine.evaluate(request("https://exact.example/a.js")) is AbpDecision.Block)
        assertEquals(AbpDecision.None, engine.evaluate(request("https://exact.example/a.js?x=1")))
        assertTrue(engine.evaluate(request("https://cdn.test/top-ad-slot?id=3")) is AbpDecision.Block)
        assertTrue(engine.evaluate(request("https://cdn.test/top-ad-slot")) is AbpDecision.Block)
        assertEquals(AbpDecision.None, engine.evaluate(request("https://cdn.test/top-ad-slotting")))
    }

    @Test
    fun `exceptions override blocks unless important`() {
        val engine = engine("||ads.example^", "@@||ads.example/allowed/", "||forced.example^${'$'}important", "@@||forced.example^")
        assertTrue(engine.evaluate(request("https://ads.example/allowed/x.js")) is AbpDecision.Allow)
        assertTrue(engine.evaluate(request("https://ads.example/other.js")) is AbpDecision.Block)
        assertTrue(engine.evaluate(request("https://forced.example/x.js")) is AbpDecision.Block)
    }

    @Test
    fun `type third party and domain options restrict matches`() {
        val engine = engine("||cdn.example.com^${'$'}image,third-party", "||widget.example^${'$'}domain=news.example")
        assertTrue(engine.evaluate(request("https://cdn.example.com/a.png", type = AbpResourceType.IMAGE)) is AbpDecision.Block)
        assertEquals(AbpDecision.None, engine.evaluate(request("https://cdn.example.com/a.js", type = AbpResourceType.SCRIPT)))
        // 同站请求不满足 third-party。
        assertEquals(
            AbpDecision.None,
            engine.evaluate(request("https://cdn.example.com/a.png", top = "www.example.com", type = AbpResourceType.IMAGE)),
        )
        assertTrue(engine.evaluate(request("https://widget.example/w.js")) is AbpDecision.Block)
        assertEquals(AbpDecision.None, engine.evaluate(request("https://widget.example/w.js", top = "blog.test")))
    }

    @Test
    fun `document exception whitelists the whole page`() {
        val engine = engine("||ads.example^", "@@||trusted.test^${'$'}document", "@@||shop.test^${'$'}elemhide")
        assertEquals(AbpDecision.None, engine.evaluate(request("https://ads.example/x.js", top = "trusted.test")))
        assertEquals(AbpResourceType.ELEMHIDE, engine.pageFlags("https://shop.test/", "shop.test"))
        assertEquals(0, engine.pageFlags("https://news.example/", "news.example"))
    }

    @Test
    fun `token selection skips wildcard adjacent fragments`() {
        val pattern = AbpFilterParser.compilePattern("/adsystem*/", matchCase = false)!!
        assertEquals(null, AbpNetworkFilterEngine.bestToken(pattern))
        val anchored = AbpFilterParser.compilePattern("/ads/banner.", matchCase = false)!!
        assertEquals("banner", AbpNetworkFilterEngine.bestToken(anchored))
    }
}
