package com.leapsea.aibrowser.ui.bookmarks

import com.leapsea.aibrowser.domain.bookmarks.Bookmark

/** 搜索只过滤仓储已经排序好的快照，不能在展示层改变用户熟悉的排列顺序。 */
object BookmarkManagementFilterPolicy {
    // trim 仅处理用户偶然输入的空白，不修改标题或 URL 本身。
    fun filter(bookmarks: List<Bookmark>, query: String): List<Bookmark> {
        val normalized = query.trim()
        // 查询为空时直接返回原列表，既避免分配也表明未进入筛选状态。
        if (normalized.isEmpty()) return bookmarks
        // contains 保持 ignoreCase 行为，同时 filter 天然维持输入集合的既有顺序。
        return bookmarks.filter { bookmark ->
            bookmark.title.contains(normalized, ignoreCase = true) ||
                bookmark.url.contains(normalized, ignoreCase = true)
        }
    }
}
