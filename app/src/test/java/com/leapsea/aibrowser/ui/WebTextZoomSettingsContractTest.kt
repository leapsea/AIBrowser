package com.leapsea.aibrowser.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** 锁定网页字号设置的交互范围，以及设置页到全部存活 Tab 的投影链路。 */
class WebTextZoomSettingsContractTest {

    @Test
    fun `settings exposes bounded text-only scale with reset action`() {
        val settings = document("res/layout/settings_section_browsing.xml")

        // 80% 到 200% 以 5% 为步长，共二十四个进度；恢复入口必须独立可用。
        assertEquals("24", element(settings, "web_text_zoom_seek_bar").getAttribute("android:max"))
        assertEquals(
            "@string/web_text_zoom_reset",
            element(settings, "web_text_zoom_reset_button").getAttribute("android:text"),
        )
        assertTrue(element(settings, "web_text_zoom_value").getAttribute("android:text").isEmpty())
    }

    @Test
    fun `browser applies scale to every tab without css injection or reload`() {
        val source = file("java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt").readText()
        val applyBlock = source.substringAfter("private fun applyTextZoom(").substringBefore("private fun applyUserAgent(")

        // WebSettings 原生缩放不会改写站点 DOM；内建首页维持应用自有的 100% 布局。
        assertTrue(source.contains("tabManager.allTabs().forEach { tab ->"))
        assertTrue(source.contains("applyUpdatedWebDisplaySettings()"))
        assertTrue(applyBlock.contains("webView.settings.textZoom"))
        assertTrue(applyBlock.contains("TextZoomPolicy.DEFAULT_PERCENT"))
        assertTrue(!applyBlock.contains("evaluateJavascript"))
        assertTrue(!applyBlock.contains("reload()"))
    }

    private fun document(relativePath: String): Document = DocumentBuilderFactory.newInstance()
        .newDocumentBuilder()
        .parse(file(relativePath))

    private fun element(document: Document, id: String): Element {
        // ID 必须唯一，否则设置绑定会变得不可预测。
        val nodes = document.getElementsByTagName("*")
        return List(nodes.length) { nodes.item(it) as Element }
            .single { it.getAttribute("android:id") == "@+id/$id" }
    }

    // 同时兼容仓库根目录与 app 模块目录两种 Gradle 工作目录。
    private fun file(relativePath: String): File =
        listOf(File("src/main/$relativePath"), File("app/src/main/$relativePath"))
            .firstOrNull(File::isFile)
            ?: error("Missing $relativePath")
}
