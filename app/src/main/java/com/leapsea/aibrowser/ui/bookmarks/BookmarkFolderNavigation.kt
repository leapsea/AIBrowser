package com.leapsea.aibrowser.ui.bookmarks

import com.leapsea.aibrowser.domain.bookmarks.BookmarkNode
import com.leapsea.aibrowser.domain.bookmarks.BookmarkNodeKind
import com.leapsea.aibrowser.domain.bookmarks.BookmarkTreeIndex

/** 目录选择器的导航快照；只有当前目录的直属子目录可以作为下一层入口。 */
class BookmarkFolderNavigation(nodes: List<BookmarkNode>, initialFolderId: String?) {
    private var index = BookmarkTreeIndex(nodes)
    var currentFolderId: String? = initialFolderId?.takeIf { index.node(it)?.kind == BookmarkNodeKind.FOLDER }
        private set

    fun currentFolder(): BookmarkNode? = currentFolderId?.let(index::node)

    fun children(): List<BookmarkNode> = index.children(currentFolderId)
        .filter { it.kind == BookmarkNodeKind.FOLDER }

    /** 点击行只能进入正在显示的直属子目录，不能用过期 ID 跳过导航层级。 */
    fun enter(folderId: String): Boolean {
        if (children().none { it.id == folderId }) return false
        currentFolderId = folderId
        return true
    }

    fun up() {
        currentFolderId = currentFolder()?.parentId
    }

    /** 仓储确认创建后才把目录加入快照，并进入新目录供用户直接选择。 */
    fun includeCreated(folder: BookmarkNode) {
        require(folder.kind == BookmarkNodeKind.FOLDER && folder.parentId == currentFolderId)
        index = BookmarkTreeIndex(index.nodes + folder)
        currentFolderId = folder.id
    }

    fun path(separator: String, rootLabel: String): String =
        currentFolderId?.let { index.path(it, separator) } ?: rootLabel
}
