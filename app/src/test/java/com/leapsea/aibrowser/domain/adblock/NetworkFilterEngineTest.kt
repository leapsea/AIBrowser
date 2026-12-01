package com.leapsea.aibrowser.domain.adblock

import org.junit.Assert.assertEquals
import org.junit.Test

class NetworkFilterEngineTest {
    private val engine = NetworkFilterEngine(
        listOf(
            rule(
                pluginId = "org.test.global",
                ruleId = "ads",
                action = NetworkFilterAction.BLOCK,
                suffix = "ads.example",
                topHosts = setOf("*"),
                priority = 10,
            ),
            rule(
                pluginId = "org.test.allow",
                ruleId = "site-exception",
                action = NetworkFilterAction.ALLOW,
                suffix = "ads.example",
                topHosts = setOf("news.example"),
                priority = 20,
            ),
        )
    )

    @Test
    fun `blocks exact and subdomain HTTPS subresources`() {
        assertEquals(
            NetworkFilterDecision.Block("org.test.global", "ads"),
            evaluate("https://cdn.ads.example/banner.js", "https://other.example/article"),
        )
        assertEquals(
            NetworkFilterDecision.Block("org.test.global", "ads"),
            evaluate("https://ads.example/pixel", "https://other.example/article"),
        )
    }

    @Test
    fun `never blocks a main frame`() {
        assertEquals(
            NetworkFilterDecision.Allow,
            evaluate("https://ads.example/", "https://other.example/", mainFrame = true),
        )
    }

    @Test
    fun `fails open without a trusted HTTPS top frame`() {
        assertEquals(NetworkFilterDecision.Allow, evaluate("https://ads.example/a", null))
        assertEquals(NetworkFilterDecision.Allow, evaluate("https://ads.example/a", "http://other.example/"))
        assertEquals(NetworkFilterDecision.Allow, evaluate("http://ads.example/a", "https://other.example/"))
    }

    @Test
    fun `does not suffix match a lookalike host`() {
        assertEquals(
            NetworkFilterDecision.Allow,
            evaluate("https://notads.example/banner.js", "https://other.example/"),
        )
    }

    @Test
    fun `higher priority site allow rule wins`() {
        assertEquals(
            NetworkFilterDecision.Allow,
            evaluate("https://ads.example/banner.js", "https://news.example/story"),
        )
    }

    private fun evaluate(requestUrl: String, topFrameUrl: String?, mainFrame: Boolean = false) = engine.evaluate(
        NetworkFilterRequest(requestUrl, topFrameUrl, "GET", mainFrame)
    )

    private fun rule(
        pluginId: String,
        ruleId: String,
        action: NetworkFilterAction,
        suffix: String,
        topHosts: Set<String>,
        priority: Int,
    ) = CompiledNetworkFilterRule(pluginId, ruleId, action, suffix, topHosts, priority, sourceOrder = 0)
}
