package com.leapsea.aibrowser.domain.adblock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 用户点选规则必须比内置规则更严格，避免把主页或明文请求加入拦截。 */
class UserNetworkFilterRulePolicyTest {
    @Test
    fun `extracts a normalized HTTPS subresource host`() {
        // query 属于单次请求，域名规则只取规范化 host。
        assertEquals(
            "cdn.ads.example",
            UserNetworkFilterRulePolicy.hostForSubresource(
                "https://CDN.Ads.Example/banner.js?slot=1",
                mainFrame = false,
            ),
        )
    }

    @Test
    fun `main frames HTTP and credential URLs cannot become user rules`() {
        // 引擎保证主页可访问，菜单层也不应展示无效动作。
        assertNull(UserNetworkFilterRulePolicy.hostForSubresource("https://ads.example/a.js", mainFrame = true))
        assertNull(UserNetworkFilterRulePolicy.hostForSubresource("http://ads.example/a.js", mainFrame = false))
        assertNull(UserNetworkFilterRulePolicy.hostForSubresource("https://user@ads.example/a.js", mainFrame = false))
    }

    @Test
    fun `host validation rejects labels that can suffix match unrelated input`() {
        // 只允许 DNS 形式域名，不把路径、端口或通配符带入持久化层。
        assertEquals("ads.example", UserNetworkFilterRulePolicy.normalizeHost("ADS.EXAMPLE."))
        assertNull(UserNetworkFilterRulePolicy.normalizeHost("ads.example/path"))
        assertNull(UserNetworkFilterRulePolicy.normalizeHost("*.ads.example"))
    }

    @Test
    fun `exact URL keeps query and rejects main frame or fragment`() {
        val url = "https://cdn.ads.example/a.js?slot=1#ignored"
        assertEquals(
            "https://cdn.ads.example/a.js?slot=1",
            UserNetworkFilterRulePolicy.urlForSubresource(url, mainFrame = false),
        )
        assertNull(UserNetworkFilterRulePolicy.urlForSubresource(url, mainFrame = true))
        assertNull(UserNetworkFilterRulePolicy.normalizeUrl("http://cdn.ads.example/a.js"))
    }
}
