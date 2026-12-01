package com.leapsea.aibrowser.ui.bookmarks

import com.leapsea.aibrowser.domain.bookmarks.BookmarkNode
import com.leapsea.aibrowser.domain.bookmarks.BookmarkNodeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 目录浏览行为与 Android 弹窗解耦，验证创建目标始终是当前可见目录。 */
class BookmarkFolderNavigationTest {
    @Test
    fun `enters an existing folder creates a child and selects the child`() {
        val navigation = BookmarkFolderNavigation(
            listOf(folder("parent", null, "Parent"), folder("sibling", null, "Sibling")),
            initialFolderId = null,
        )

        assertEquals(listOf("parent", "sibling"), navigation.children().map(BookmarkNode::id))
        assertTrue(navigation.enter("parent"))
        assertEquals("parent", navigation.currentFolderId)
        // 根级兄弟目录不能在父目录内被当作当前子项直接打开。
        assertFalse(navigation.enter("sibling"))

        navigation.includeCreated(folder("child", "parent", "Child"))
        assertEquals("child", navigation.currentFolder()?.id)
        assertEquals("Parent › Child", navigation.path(" › ", "All bookmarks"))
        // 返回上级后还能继续在父目录中选择已有或新建的子目录。
        navigation.up()
        assertEquals("parent", navigation.currentFolderId)
        assertEquals(listOf("child"), navigation.children().map(BookmarkNode::id))
        assertTrue(navigation.enter("child"))
    }

    @Test
    fun `missing initial folder falls back to root`() {
        val navigation = BookmarkFolderNavigation(listOf(folder("parent", null, "Parent")), "deleted")

        // 收藏弹窗停留期间目录可能被其他页面删除；失效目标不能继续保存。
        assertEquals(null, navigation.currentFolderId)
        assertEquals("All bookmarks", navigation.path(" › ", "All bookmarks"))
        assertEquals(listOf("parent"), navigation.children().map(BookmarkNode::id))
    }

    /** 测试节点只保留层级、标题及排序信息，不依赖 SQLite 或图标。 */
    private fun folder(id: String, parentId: String?, title: String) = BookmarkNode(
        id = id,
        kind = BookmarkNodeKind.FOLDER,
        parentId = parentId,
        title = title,
        url = null,
        iconPath = null,
        position = 0,
        createdAtEpochMs = 0L,
        updatedAtEpochMs = 0L,
    )
}
