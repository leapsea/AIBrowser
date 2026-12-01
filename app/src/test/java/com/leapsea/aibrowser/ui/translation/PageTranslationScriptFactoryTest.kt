package com.leapsea.aibrowser.ui.translation

import com.leapsea.aibrowser.domain.translation.PageTextSegment
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 锁定 WebView 脚本的有界数据协议与转义规则。
 * JVM 不执行真实 DOM，设备侧仍需验证可见性判断和动态页面回填。
 */
class PageTranslationScriptFactoryTest {
    @Test
    fun `extraction codec handles WebView outer JSON encoding`() {
        val payload = """{"items":[{"id":0,"text":" Hello "}],"truncated":true}"""
        val decoded = PageTranslationDomResultCodec.decodeExtraction(JSONObject.quote(payload))

        assertEquals(listOf(PageTextSegment(0, " Hello ")), decoded?.segments)
        assertTrue(decoded?.truncated == true)
        assertNull(PageTranslationDomResultCodec.decodeExtraction("not-json"))
    }

    @Test
    fun `language probe carries declaration and bounded visible text`() {
        // 网页声明与文本样本必须同时穿过 WebView 的外层 JSON 编码。
        val payload = """{"declared":"da-DK","sample":"Hej verden"}"""
        val decoded = PageTranslationDomResultCodec.decodeLanguageProbe(JSONObject.quote(payload))

        assertEquals("da-DK", decoded?.declaredLanguageTag)
        assertEquals("Hej verden", decoded?.visibleTextSample)
        assertTrue(PageTranslationScriptFactory.languageProbe().contains("totalChars < 4000"))
        assertNull(PageTranslationDomResultCodec.decodeLanguageProbe("false"))
    }

    @Test
    fun `fixed scripts exclude executable page content and serialize translations as data`() {
        // 非 ASCII 内容也必须进入候选集合，源语言不再局限于英语。
        val extract = PageTranslationScriptFactory.extractPending()
        val apply = PageTranslationScriptFactory.apply(
            listOf(PageTextSegment(0, "中文 \"引号\" </script>")),
        )

        assertTrue(extract.contains("NodeFilter.SHOW_TEXT"))
        assertTrue(extract.contains("/[A-Za-z]/"))
        assertTrue(extract.contains("[^\\x00-\\x7F]"))
        assertTrue(extract.contains("items.length >= 96"))
        assertTrue(extract.contains("totalChars + core.length > 16000"))
        assertTrue(extract.contains("new MutationObserver"))
        assertTrue(PageTranslationScriptFactory.hasPendingMutation().contains("state.dirty"))
        assertTrue(apply.contains("中文"))
        assertTrue(apply.contains("\\\"引号\\\""))
        assertTrue(apply.contains("</script>") || apply.contains("<\\/script>"))
        assertFalse(apply.contains("eval("))
        assertFalse(apply.contains("new Function"))
    }

    @Test
    fun `boolean codec accepts only actual WebView true result`() {
        assertTrue(PageTranslationDomResultCodec.decodeBoolean("true"))
        assertFalse(PageTranslationDomResultCodec.decodeBoolean("\"true\""))
        assertFalse(PageTranslationDomResultCodec.decodeBoolean(null))
    }

    @Test
    fun `apply codec reports applied and stale dynamic nodes`() {
        // 页面抢先修改的节点只能计为 stale，不能被旧译文覆盖。
        val payload = JSONObject.quote("""{"applied":3,"stale":1}""")
        val result = PageTranslationDomResultCodec.decodeApplyResult(payload)

        assertEquals(3, result?.appliedCount)
        assertEquals(1, result?.staleCount)
        assertNull(PageTranslationDomResultCodec.decodeApplyResult("false"))
    }
}
