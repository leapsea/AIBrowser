package com.leapsea.aibrowser.ui.tabs

/** 记录被重置回首页的 Tab 在导航完成后必须执行的那一次历史清空。 */
class HistoryResetTracker {
    private val markersByTabId = mutableMapOf<String, Marker>()

    fun markPending(tabId: String, homeUrl: String) {
        markersByTabId[tabId] = Marker(expectedHomeUrl = homeUrl)
    }

    /** 标记本次重置发起的首页导航（而非更早的加载）已经开始。 */
    fun markHomeNavigationStarted(tabId: String, startedUrl: String) {
        val marker = markersByTabId[tabId] ?: return
        if (startedUrl == marker.expectedHomeUrl) marker.homeNavigationStarted = true
    }

    /**
     * 在已标记的首页导航完成后恰好返回一次 true。用户配置的首页可能重定向，完成时的 URL 会不同，因此以开始时的身份而非最终 URL 判断。
     */
    fun consumeAfterHomeFinished(tabId: String): Boolean {
        val marker = markersByTabId[tabId] ?: return false
        if (!marker.homeNavigationStarted) return false
        markersByTabId.remove(tabId)
        return true
    }

    fun remove(tabId: String) {
        markersByTabId.remove(tabId)
    }

    fun clear() {
        markersByTabId.clear()
    }

    private data class Marker(
        val expectedHomeUrl: String,
        var homeNavigationStarted: Boolean = false,
    )
}
