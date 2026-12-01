package com.leapsea.aibrowser.domain.adblock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 元素隐藏索引：通用、站点、例外、排除域与页面级标志的组合。 */
class AbpCosmeticFilterIndexTest {
    private fun index(vararg lines: String) =
        AbpCosmeticFilterIndex(lines.mapNotNull { AbpFilterParser.parseLine(it) as? AbpCosmeticRule })

    @Test
    fun `combines generic and site rules minus exceptions`() {
        val index = index("##.ad", "##.banner", "~safe.example##.promo", "news.example##.sponsor", "news.example#@#.banner", "#@#.never")
        assertEquals(listOf(".sponsor", ".ad", ".promo"), index.selectorsFor("m.news.example"))
        assertEquals(listOf(".ad", ".banner"), index.selectorsFor("www.safe.example"))
    }

    @Test
    fun `page flags disable generic or all hiding`() {
        val index = index("##.ad", "shop.example##.sponsor")
        assertEquals(listOf(".sponsor"), index.selectorsFor("shop.example", AbpResourceType.GENERICHIDE))
        assertTrue(index.selectorsFor("shop.example", AbpResourceType.ELEMHIDE).isEmpty())
    }

    @Test
    fun `css output is chunked hiding rules`() {
        val css = AbpCosmeticFilterIndex.css((1..450).map { ".a$it" })
        assertEquals(3, css.lines().count { it.endsWith("{ display: none !important; }") })
        assertEquals("", AbpCosmeticFilterIndex.css(emptyList()))
    }
}
