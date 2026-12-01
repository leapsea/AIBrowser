package com.leapsea.aibrowser.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 静态契约锁定 WebView 初始化、自动化固定和 renderer 恢复的关键接线。 */
class TabWebViewPoolContractTest {
    @Test
    fun `cold start creates metadata before initializing only selected tab`() {
        // 元数据恢复路径不得间接调用 webViewFactory。
        val manager = source("java/com/leapsea/aibrowser/ui/tabs/TabSessionManager.kt")
        val restore = manager.substringAfter("fun restoreOrCreate").substringBefore("fun createTab(")
        val metadata = manager.substringAfter("private fun createFromRecord").substringBefore("private fun initializeWebView")

        assertTrue(restore.contains("forEach(::createFromRecord)"))
        assertTrue(restore.contains("selectTab(selected)"))
        assertTrue(!metadata.contains("webViewFactory("))
        assertTrue(manager.contains("initializeWebView(selected)"))
    }

    @Test
    fun `automation tabs are pinned and renderer termination is handled`() {
        // 固定策略和 renderer 接管必须同时接入生产 Activity。
        val manager = source("java/com/leapsea/aibrowser/ui/tabs/TabSessionManager.kt")
        val browser = source("java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt")
        // 自动化 Tab 固定随自动化投影迁入 AutomationUiController。
        val automation = source("java/com/leapsea/aibrowser/ui/browser/AutomationUiController.kt")
        // renderer 回调随 WebViewClient 拆入 BrowserWebViewFactory，Activity 只把工厂交给 TabSessionManager。
        val webViewFactory = source("java/com/leapsea/aibrowser/ui/browser/BrowserWebViewFactory.kt")
        val rendererGone = webViewFactory.substringAfter("override fun onRenderProcessGone")
            .substringBefore("override fun shouldInterceptRequest")

        assertTrue(manager.contains("fun updateAutomationPinnedTabs"))
        // 自动化页与独立小窗的视频来源页共用固定判断。
        assertTrue(manager.contains("automationPinned = isPinned(tab.id)"))
        assertTrue(manager.contains("tabId in automationPinnedTabIds || tabId == mediaPinnedTabId"))
        assertTrue(automation.contains("tabManager.updateAutomationPinnedTabs("))
        assertTrue(browser.contains("webViewFactory = webViewFactory::createWebView"))
        assertTrue(webViewFactory.contains("override fun onRenderProcessGone"))
        assertTrue(rendererGone.contains("recoverAfterRenderProcessGone(tabId, view)"))
        assertTrue(rendererGone.contains("return true"))
    }

    @Test
    fun `settings exposes only three supported live page counts`() {
        // XML 仅暴露 3/4/5，存储边界仍需防御旧值与非 UI 调用。
        val layout = source("res/layout/settings_section_tabs.xml")
        val repository = source("java/com/leapsea/aibrowser/data/tabs/SharedPreferencesTabWebViewPoolSettingsRepository.kt")

        assertTrue(layout.contains("@+id/webview_pool_size_3"))
        assertTrue(layout.contains("@+id/webview_pool_size_4"))
        assertTrue(layout.contains("@+id/webview_pool_size_5"))
        assertTrue(repository.contains("TabWebViewPoolPolicy.normalizeStored"))
        assertTrue(repository.contains("TabWebViewPoolPolicy.requireSelectable"))
    }

    @Test
    fun `tab list renders dormant tab metadata without requiring a webview`() {
        // Tab 列表绑定已从 BrowserActivity 拆入 TabPanelController。
        val browser = source("java/com/leapsea/aibrowser/ui/browser/TabPanelController.kt")
        val location = browser.substringAfter("private fun displayTabLocation")
            .substringBefore("private fun bindTabDropTarget")
        val icon = browser.substringAfter("private fun bindTabListIcon")
            .substringBefore("private fun createTabAtConfiguredHome")

        // Tab 列表会遍历休眠页，这两个绑定路径只能安全读取可空实例。
        assertTrue(location.contains("tab.webViewOrNull?.url ?: tab.url"))
        assertTrue(icon.contains("tab.webViewOrNull?.url ?: tab.url"))
        assertFalse(location.contains("tab.webView.url"))
        assertFalse(icon.contains("tab.webView.url"))
    }

    private fun source(relative: String): String = listOf(
        // 同时兼容项目根目录和 app 模块目录两种定向测试启动位置。
        File("app/src/main/$relative"),
        File("src/main/$relative"),
    ).firstOrNull(File::isFile)?.readText() ?: error("Missing $relative")
}
