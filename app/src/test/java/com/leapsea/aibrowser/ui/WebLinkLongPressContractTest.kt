package com.leapsea.aibrowser.ui

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 用源码契约锁定 WebView 与 Tab/下载边界的组装方式，避免 UI 重构时改变产品语义。
 */
class WebLinkLongPressContractTest {
    // WebView 长按监听随 WebView 构造从 BrowserActivity 拆入 BrowserWebViewFactory。
    private val source = File("src/main/java/com/leapsea/aibrowser/ui/browser/BrowserWebViewFactory.kt").readText()
    // 链接操作菜单与下载交接已从 BrowserActivity 拆入 WebLinkActionsController。
    private val linkActions = File("src/main/java/com/leapsea/aibrowser/ui/browser/WebLinkActionsController.kt").readText()

    @Test
    fun `long press exposes only specified actions for web links`() {
        val listener = source
            .substringAfter("setOnLongClickListener { target ->")
            .substringBefore("\n    }\n\n    }")

        // 普通文本和独立图片的长按必须继续由 WebView 处理。
        assertTrue(listener.contains("WebView.HitTestResult.SRC_ANCHOR_TYPE"))
        assertTrue(listener.contains("WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE"))
        assertTrue(listener.contains("if (!linkHit) return@setOnLongClickListener false"))
        assertTrue(listener.contains("DownloadUrlPolicy.requireHttpOrHttps"))
        assertTrue(listener.contains("webLinks.showWebLinkActions(tabId, safeUrl)"))

        val menu = functionBody("fun showWebLinkActions")
        assertTrue(menu.contains("R.string.web_link_open_new_tab"))
        assertTrue(menu.contains("R.string.web_link_download"))
        assertTrue(menu.contains("R.string.web_link_copy"))
        assertTrue(menu.contains("openWebLinkInSourceGroup(sourceTabId, safeUrl)"))
        assertTrue(menu.contains("onWebViewDownload(safeUrl, requestHeaders = headers)"))
        assertTrue(menu.contains("downloadHeadersFor("))
        assertTrue(menu.contains("copyWebLink(safeUrl)"))
        assertFalse(menu.contains("network_request_open_text"))
        assertFalse(menu.contains("network_request_preview_image"))
    }

    @Test
    fun `new tab is created inside the source tab group`() {
        val openAction = functionBody("private fun openWebLinkInSourceGroup")

        // 明确使用源 Tab 的 groupId，避免意外创建新分组或落入其他分组。
        assertTrue(openAction.contains("tabManager.findTab(sourceTabId)?.groupId"))
        assertTrue(openAction.contains("tabManager.createTabInGroup(sourceGroupId, safeUrl)"))
        assertFalse(openAction.contains("createTabInNewGroup"))
    }

    @Test
    fun `copy action writes the validated link and shows privacy notice`() {
        val copyAction = functionBody("private fun copyWebLink")

        // 禁止从 WebView 再次抽取未校验内容，剪贴板只消费菜单传入的 safeUrl。
        assertTrue(copyAction.contains("ClipData.newPlainText"))
        assertTrue(copyAction.contains("safeUrl"))
        assertTrue(copyAction.contains("R.string.download_link_copied_privacy"))
    }

    private fun functionBody(signature: String): String {
        return linkActions.substringAfter(signature).substringBefore("\n    }\n")
    }
}
