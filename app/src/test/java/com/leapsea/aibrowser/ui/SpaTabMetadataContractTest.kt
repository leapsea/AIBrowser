package com.leapsea.aibrowser.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 锁定 SPA 不经过完整页面加载时，标题与地址仍能进入持久 Tab 摘要。 */
class SpaTabMetadataContractTest {
    private val browser = source().readText()
    // Chrome/WebViewClient 回调已拆入 BrowserWebViewFactory；共享投影入口仍留在 Activity。
    private val webViewFactory = source("BrowserWebViewFactory.kt").readText()

    @Test
    fun `title and history callbacks share live tab metadata projection`() {
        val chrome = factoryRegion("webChromeClient = object", "webViewClient = object")
        val history = factoryRegion("override fun doUpdateVisitedHistory", "override fun shouldInterceptRequest")

        // title 和 History API 必须走同一个入口，避免两套回写规则随重构产生差异。
        assertTrue(chrome.contains("override fun onReceivedTitle"))
        assertTrue(chrome.contains("updateTabFromLivePageChange(tabId, pageUrl, title)"))
        assertTrue(history.contains("updateTabFromLivePageChange(tabId, url, view.title)"))
    }

    @Test
    fun `live projection updates tab but preserves an edited address draft`() {
        val helper = region("private fun updateTabFromLivePageChange", "private fun cancelCheckInForSourceChange")

        // Tab 列表始终更新；只有 location 真正变化且地址栏未编辑时才刷新原生 chrome。
        assertTrue(helper.contains("val locationChanged = tab.url != url"))
        assertTrue(helper.contains("if (!locationChanged && tab.title == title) return"))
        assertTrue(helper.contains("tabManager.updateTab(tabId, url, title)"))
        assertTrue(helper.contains("if (!urlInput.hasFocus()) syncAddressBarFromPage(url)"))
        assertTrue(helper.contains("refreshNavigationControls()"))
    }

    private fun region(start: String, end: String): String = browser.substringAfter(start).substringBefore(end)

    private fun factoryRegion(start: String, end: String): String =
        webViewFactory.substringAfter(start).substringBefore(end)

    // 测试同时支持从仓库根目录或 app 模块执行。
    private fun source(name: String = "BrowserActivity.kt"): File = listOf(
        File("app/src/main/java/com/leapsea/aibrowser/ui/browser/$name"),
        File("src/main/java/com/leapsea/aibrowser/ui/browser/$name"),
    ).firstOrNull(File::isFile) ?: error("Missing $name")
}
