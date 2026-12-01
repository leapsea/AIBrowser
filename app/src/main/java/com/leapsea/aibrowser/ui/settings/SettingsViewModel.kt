package com.leapsea.aibrowser.ui.settings

import androidx.lifecycle.ViewModel

/**
 * 设置一级页的跨重建状态：只记录收藏数据是否变化过，退出设置时一次性通知浏览器刷新首页。
 * 进程恢复时由 Activity 从 Bundle 导入同一标志；业务设置值仍以各 Repository 为事实来源。
 */
internal class SettingsViewModel : ViewModel() {
    var bookmarkChangesPending: Boolean = false
        private set
    private var restored = false

    fun restore(bookmarkChangesPending: Boolean) {
        if (restored) return
        restored = true
        this.bookmarkChangesPending = bookmarkChangesPending
    }

    fun markBookmarksChanged() {
        bookmarkChangesPending = true
    }
}
