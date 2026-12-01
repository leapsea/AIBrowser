package com.leapsea.aibrowser.ui.bookmarks

/** 管理页只通过值对象返回导航和首页刷新的最小结果，避免持有 BrowserActivity。 */
object BookmarkManagementContract {
    // Extra 名称是跨 Activity 的公开边界，禁止从 UI 文案或 View ID 派生。
    const val EXTRA_OPEN_URL = "com.leapsea.aibrowser.extra.BOOKMARK_OPEN_URL"
    const val EXTRA_OPEN_TARGET = "com.leapsea.aibrowser.extra.BOOKMARK_OPEN_TARGET"
    const val EXTRA_CHANGED = "com.leapsea.aibrowser.extra.BOOKMARK_CHANGED"
    const val STATE_CHANGED = "com.leapsea.aibrowser.state.BOOKMARK_CHANGED"
    const val STATE_CURRENT_PARENT_ID = "com.leapsea.aibrowser.state.BOOKMARK_CURRENT_PARENT_ID"

    // 纯结果对象让导航和刷新语义可单测，而 Android Intent 只负责传输。
    enum class OpenTarget { CURRENT_TAB, NEW_TAB_CURRENT_GROUP, NEW_GROUP }

    data class Result(
        val openUrl: String? = null,
        val openTarget: OpenTarget = OpenTarget.CURRENT_TAB,
        val changed: Boolean = false,
    )

    /** 重建后只恢复已经成功持久化的变更信号，不能把未保存的编辑输入误报为变更。 */
    fun restoredChanged(savedChanged: Boolean?): Boolean = savedChanged == true
}
