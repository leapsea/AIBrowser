package com.leapsea.aibrowser.ui.tabs

import android.view.View
import android.webkit.WebView

/**
 * Tab/文档焦点行为的扩展点。
 *
 * 生产实现为方案 A。未来的方案 B 可以通过显式的 document-start 桥接实现而无需改动 TabSessionManager，但本项目目前没有安装任何 JS 伪装。
 */
interface TabFocusStrategy {
    val id: String

    fun onTabCreated(webView: WebView)

    fun applySelection(tabs: Collection<BrowserTabSession>, selectedTabId: String)
}

/** 只让当前页进入 View 绘制链路，保活的后台实例仍可直接执行导航和脚本。 */
class PooledWebViewFocusStrategy : TabFocusStrategy {
    override val id: String = "pooled-webviews"

    override fun onTabCreated(webView: WebView) {
        webView.visibility = View.GONE
    }

    override fun applySelection(tabs: Collection<BrowserTabSession>, selectedTabId: String) {
        tabs.forEach { tab ->
            val selected = tab.id == selectedTabId
            tab.webViewOrNull?.apply {
                visibility = if (selected) View.VISIBLE else View.GONE
                alpha = 1f
                importantForAccessibility = if (selected) {
                    View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                } else {
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                }
            }
        }
        tabs.firstOrNull { it.id == selectedTabId }?.webViewOrNull?.bringToFront()
    }
}
