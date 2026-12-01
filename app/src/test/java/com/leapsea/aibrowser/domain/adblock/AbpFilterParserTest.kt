package com.leapsea.aibrowser.domain.adblock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ABP 解析器：支持的语法必须准确编译，不支持的语义必须整条跳过而不是放宽成全局拦截。 */
class AbpFilterParserTest {
    @Test
    fun `parses metadata network and cosmetic rules`() {
        val result = AbpFilterParser.parse(
            """
            [Adblock Plus 2.0]
            ! Title: EasyList Test
            ! Expires: 4 days (update frequency)
            ||ads.example^
            @@||ads.example/allowed^${'$'}script
            ##.ad-banner
            example.com,~shop.example.com##.sponsor
            example.com#@#.ad-banner
            """.trimIndent(),
        )
        assertEquals(AbpListMetadata("EasyList Test", 96), result.metadata)
        assertEquals(2, result.networkRules.size)
        assertEquals(3, result.cosmeticRules.size)
        assertEquals(0, result.skippedRules)
        val exception = result.networkRules[1]
        assertTrue(exception.exception)
        assertEquals(AbpResourceType.SCRIPT, exception.typeMask)
        val sponsor = result.cosmeticRules[1]
        assertEquals(listOf("example.com"), sponsor.includeDomains)
        assertEquals(listOf("shop.example.com"), sponsor.excludeDomains)
    }

    @Test
    fun `options are compiled instead of ignored`() {
        val rule = AbpFilterParser.parseLine("||tracker.example^${'$'}third-party,script,domain=a.com|~b.a.com") as AbpNetworkRule
        assertEquals(true, rule.thirdParty)
        assertEquals(AbpResourceType.SCRIPT, rule.typeMask)
        assertEquals(listOf("a.com"), rule.includeDomains)
        assertEquals(listOf("b.a.com"), rule.excludeDomains)
        assertEquals("tracker.example", rule.pattern.hostAnchor)
        val negated = AbpFilterParser.parseLine("||cdn.example^${'$'}~image") as AbpNetworkRule
        assertEquals(0, negated.typeMask and AbpResourceType.IMAGE)
        assertTrue(negated.typeMask and AbpResourceType.SCRIPT != 0)
    }

    @Test
    fun `unsupported semantics skip the whole rule`() {
        // 这些选项会改写响应或依赖专有语义，忽略选项会造成误拦，因此整条跳过。
        listOf(
            "||example.com^${'$'}csp=script-src 'none'",
            "||example.com^${'$'}redirect=noopjs",
            "||example.com^${'$'}removeparam=utm_source",
            "/banner[0-9]+/",
            "||popup.example^${'$'}popup",
            "||page.example^${'$'}document",
            "example.com#?#.ad:-abp-has(.x)",
            "example.com##+js(nobab)",
            "example.com#\$#body { color: red }",
            "##.a { display: block }",
            "*",
        ).forEach { line -> assertNull(line, AbpFilterParser.parseLine(line)) }
    }

    @Test
    fun `document exceptions are kept as page level rules`() {
        val rule = AbpFilterParser.parseLine("@@||trusted.example^${'$'}document") as AbpNetworkRule
        assertTrue(rule.exception)
        assertEquals(AbpResourceType.DOCUMENT, rule.typeMask)
        val hide = AbpFilterParser.parseLine("@@||trusted.example^${'$'}generichide") as AbpNetworkRule
        assertEquals(AbpResourceType.GENERICHIDE, hide.typeMask)
    }

    @Test
    fun `selector validation blocks css injection`() {
        assertTrue(AbpFilterParser.isSupportedSelector("div[class^=\"ad-\"] > a"))
        assertFalse(AbpFilterParser.isSupportedSelector(".a} body {display:none"))
        assertFalse(AbpFilterParser.isSupportedSelector(".a/* comment */"))
        assertFalse(AbpFilterParser.isSupportedSelector(".a:has-text(Ad)"))
    }

    @Test
    fun `hash inside network url is not treated as cosmetic`() {
        val rule = AbpFilterParser.parseLine("||example.com/page#ad") as AbpNetworkRule
        assertEquals("example.com", rule.pattern.hostAnchor)
        assertEquals("/page#ad", rule.pattern.glob)
    }
}
