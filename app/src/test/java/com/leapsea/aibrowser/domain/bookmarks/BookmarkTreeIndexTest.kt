package com.leapsea.aibrowser.domain.bookmarks

import org.junit.Assert.*
import org.junit.Test

/** 用混排目录、祖先命中和损坏环验证索引与 UI 所依赖的真实查询语义。 */
class BookmarkTreeIndexTest {
    @Test fun childrenKeepMixedPositionAndSearchIncludesAncestorTitles() {
        // 根层书签排在文件夹之前，防止索引重新引入文件夹置顶的排序。
        val folder = node("f", null, "Work", 1, folder = true)
        val rootBookmark = node("r", null, "Root", 0)
        val child = node("c", "f", "Child", 0)
        val index = BookmarkTreeIndex(listOf(folder, rootBookmark, child))
        assertEquals(listOf("r", "f"), index.children(null).map { it.id })
        // 子书签自身无关键词，必须通过父目录路径命中。
        assertEquals(listOf("f", "c"), index.search("work", " › ").map { it.id })
        assertEquals("Work", index.path("f", " › "))
    }

    @Test fun fiftyThousandNodesShareParentIndexWithoutLosingMatches() {
        // 使用产品允许的节点上限验证数量和查找，不用不稳定的耗时阈值判定通过。
        val folder = node("f", null, "Shared ancestor", 0, folder = true)
        val nodes = listOf(folder) + (1 until 50_000).map { node("b$it", "f", "Item $it", it - 1) }
        val index = BookmarkTreeIndex(nodes)
        assertEquals(49_999, index.children("f").size)
        // 目录自身与全部后代都应出现，缓存共享不能遗漏任何叶子节点。
        assertEquals(50_000, index.search("ancestor", " / ").size)
        assertEquals("b49999", index.node("b49999")?.id)
    }

    @Test fun malformedCycleAndMissingParentTerminate() {
        // 数据库损坏形成环时必须有界退出，不能卡死后台搜索线程。
        val index = BookmarkTreeIndex(listOf(node("a", "b", "A", 0, true), node("b", "a", "B", 0, true)))
        assertEquals("B / A", index.path("a", " / "))
        // 已删除父节点视为空路径，读取侧不尝试隐式重建目录。
        assertEquals("", index.path("missing", " / "))
    }

    private fun node(id: String, parent: String?, title: String, position: Int, folder: Boolean = false) = BookmarkNode(
        id = id, kind = if (folder) BookmarkNodeKind.FOLDER else BookmarkNodeKind.BOOKMARK,
        parentId = parent, title = title, url = if (folder) null else "https://example.com/$id", iconPath = null,
        position = position, createdAtEpochMs = 1L, updatedAtEpochMs = 1L,
    )
}
