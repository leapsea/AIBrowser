package com.leapsea.aibrowser.domain.bookmarks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * 这些测试只覆盖纯 Kotlin 契约，不用 Android SQLite stub 伪装持久化成功。
 * Repository 的外键、索引、回滚和级联删除仍需由仪器测试在真实 SQLite 上验证。
 * 此处锁定 Codec/UI 依赖的深度计算和旧首页映射语义。
 */
class BookmarkTreePolicyTest {
    @Test
    fun `draft stats count folders and bookmarks with target depth`() {
        // 同时包含宽度和深度，避免实现只统计文件夹而漏掉收藏节点。
        val draft = BookmarkTreeDraft(
            listOf(
                FolderDraft(
                    "Toolbar",
                    listOf(
                        BookmarkDraft("https://one.test", "One"),
                        FolderDraft("Nested", listOf(BookmarkDraft("https://two.test", "Two"))),
                    ),
                ),
            ),
        )

        // 目标目录位于第 4 层，两层子目录使最深目录位于第 6 层。
        val stats = BookmarkTreePolicy.validateDraft(draft, baseDepth = 4)

        // 节点计数仍包含两个收藏；只有 maxDepth 排除书签叶子的额外层级。
        assertEquals(4, stats.nodeCount)
        assertEquals(6, stats.maxDepth)
    }

    @Test
    fun `thirty two folder levels may contain a bookmark`() {
        /*
         * 深度上限定义的是文件夹层级，收藏只是第 32 层目录的内容。
         * 因此叶子收藏不应被误计为第 33 层。
         */
        var entry: BookmarkEntryDraft = BookmarkDraft("https://deep.test", "Deep")
        repeat(BookmarkTreePolicy.MAX_DEPTH) { index ->
            entry = FolderDraft("Folder-$index", listOf(entry))
        }

        // 这个成功路径防止实现回退为将最内层收藏误算成目录。
        val stats = BookmarkTreePolicy.validateDraft(BookmarkTreeDraft(listOf(entry)), baseDepth = 0)

        assertEquals(BookmarkTreePolicy.MAX_DEPTH, stats.maxDepth)
    }

    @Test
    fun `draft rejects the thirty third folder level`() {
        var entry: BookmarkEntryDraft = BookmarkDraft("https://deep.test", "Deep")
        // 在合法的 32 层外再包裹一层目录，这一层必须被拒绝。
        repeat(BookmarkTreePolicy.MAX_DEPTH + 1) { index ->
            entry = FolderDraft("Folder-$index", listOf(entry))
        }

        val error = assertThrows(IllegalArgumentException::class.java) {
            BookmarkTreePolicy.validateDraft(BookmarkTreeDraft(listOf(entry)), baseDepth = 0)
        }

        // 错误码是 Repository 转换 AppError 和 UI 本地化的跨层契约，不只断言异常类型。
        assertEquals("BOOKMARK_DEPTH_LIMIT", error.message)
    }

    @Test
    fun `move depth counts folders but not bookmark leaves`() {
        // 单个收藏的目录高度为 0，所以可以移入第 32 层目录。
        assertEquals(32, BookmarkTreePolicy.validateMoveDepth(32, 0))
        // 一层文件夹可移入第 31 层，但不能移入第 32 层。
        assertEquals(32, BookmarkTreePolicy.validateMoveDepth(31, 1))
        // 目标深度和子目录高度都是目录数，两者相加不包含书签叶子。
        val error = assertThrows(IllegalArgumentException::class.java) {
            BookmarkTreePolicy.validateMoveDepth(32, 1)
        }
        assertEquals("BOOKMARK_DEPTH_LIMIT", error.message)
    }

    @Test
    fun `bookmark node maps to legacy bookmark without losing tree coordinates`() {
        // 兼容 Bookmark 保留 parentId/position，后续首页升级时无需再破坏式扩展该 DTO。
        val node = BookmarkNode(
            id = "bookmark-id",
            kind = BookmarkNodeKind.BOOKMARK,
            parentId = "folder-id",
            title = "Example",
            url = "https://example.test",
            iconPath = "icons/example.png",
            position = 3,
            createdAtEpochMs = 10,
            updatedAtEpochMs = 20,
        )

        val bookmark = requireNotNull(node.asBookmark())
        // 层级坐标保留在兼容 DTO 中，避免首页投影后丢失导出所需的定位信息。
        assertEquals("folder-id", bookmark.parentId)
        assertEquals(3, bookmark.position)
    }

    @Test
    fun `folder never leaks into legacy bookmark list`() {
        val folder = BookmarkNode(
            "folder-id",
            BookmarkNodeKind.FOLDER,
            null,
            "Folder",
            null,
            null,
            0,
            1,
            1,
        )

        // 旧首页只理解可导航收藏，文件夹必须在映射边界被排除。
        assertNull(folder.asBookmark())
    }

    @Test
    fun `sibling reorder accepts a complete mixed node permutation`() {
        val folder = node("folder", BookmarkNodeKind.FOLDER, 0)
        val bookmark = node("bookmark", BookmarkNodeKind.BOOKMARK, 1)

        assertEquals(
            listOf("bookmark", "folder"),
            BookmarkSiblingOrderPolicy.orderedIds(listOf(folder, bookmark), listOf("bookmark", "folder")),
        )
    }

    @Test
    fun `sibling reorder rejects duplicate missing and unknown ids`() {
        val nodes = listOf(node("one", BookmarkNodeKind.FOLDER, 0), node("two", BookmarkNodeKind.BOOKMARK, 1))
        // 任一脏集合都必须在 Repository 写入临时 position 前失败。
        assertThrows(com.leapsea.aibrowser.core.AppError.InvalidInput::class.java) {
            BookmarkSiblingOrderPolicy.orderedIds(nodes, listOf("one", "one"))
        }
        assertThrows(com.leapsea.aibrowser.core.AppError.InvalidInput::class.java) {
            BookmarkSiblingOrderPolicy.orderedIds(nodes, listOf("one"))
        }
        assertThrows(com.leapsea.aibrowser.core.AppError.InvalidInput::class.java) {
            BookmarkSiblingOrderPolicy.orderedIds(nodes, listOf("one", "unknown"))
        }
    }

    private fun node(id: String, kind: BookmarkNodeKind, position: Int) = BookmarkNode(
        id = id,
        kind = kind,
        parentId = null,
        title = id,
        url = if (kind == BookmarkNodeKind.BOOKMARK) "https://$id.test" else null,
        iconPath = null,
        position = position,
        createdAtEpochMs = 1,
        updatedAtEpochMs = 1,
    )
}
