package com.leapsea.aibrowser.ui.bookmarks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BookmarkTransferCoordinatorTest {
    // 该测试直接调用单例，专门锁定“页面已恢复、导入后来完成”的时序而非 Android 生命周期细节。
    @Test
    fun `late successful import notifies registered listener after revision is committed`() {
        val revisions = mutableListOf<Long>()
        val listener = BookmarkTransferCoordinator.ImportListener { revision ->
            // 回调中的快照必须已包含同一 revision，Browser 才能立即安全地刷新内部首页。
            assertEquals(revision, BookmarkTransferCoordinator.snapshot().bookmarkRevision)
            revisions += revision
        }
        BookmarkTransferCoordinator.addImportListener(listener)
        try {
            // 模拟 Browser 已经恢复并注册后，文件提供方才结束导入的生命周期窗口。
            assertTrue(BookmarkTransferCoordinator.begin(BookmarkTransferCoordinator.Operation.IMPORT))
            BookmarkTransferCoordinator.finish(importedResult())
            // 成功导入只能产生一次通知，Set 注册语义不会因重复入口造成双重刷新。
            assertEquals(1, revisions.size)
        } finally {
            // 单例 Coordinator 在 JVM 测试间共享，必须移除回调以免泄漏到下一条断言。
            BookmarkTransferCoordinator.removeImportListener(listener)
        }
    }

    @Test
    fun `export completion does not notify import listener`() {
        // 监听名称刻意限定 import，防止未来把导出完成也误接成首页内容更新。
        var notified = false
        val listener = BookmarkTransferCoordinator.ImportListener { notified = true }
        BookmarkTransferCoordinator.addImportListener(listener)
        try {
            // 导出不改变收藏树；即使完成也不能要求 Browser 重载首页。
            assertTrue(BookmarkTransferCoordinator.begin(BookmarkTransferCoordinator.Operation.EXPORT))
            BookmarkTransferCoordinator.finish(BookmarkTransferCoordinator.Result.Exported(bookmarks = 0, folders = 0))
            assertFalse(notified)
        } finally {
            BookmarkTransferCoordinator.removeImportListener(listener)
        }
    }

    @Test
    fun `completion result can be consumed only once without clearing bookmark revision`() {
        assertTrue(BookmarkTransferCoordinator.begin(BookmarkTransferCoordinator.Operation.IMPORT))
        BookmarkTransferCoordinator.finish(importedResult())
        val revision = BookmarkTransferCoordinator.snapshot().bookmarkRevision

        assertTrue(BookmarkTransferCoordinator.consumeResult() is BookmarkTransferCoordinator.Result.Imported)
        assertEquals(null, BookmarkTransferCoordinator.consumeResult())
        // 一次性 Toast 事件和持久到进程生命周期的首页刷新游标必须相互独立。
        assertEquals(revision, BookmarkTransferCoordinator.snapshot().bookmarkRevision)
    }

    @Test
    fun `completion notifies the currently registered transfer surface`() {
        var notifications = 0
        val listener = BookmarkTransferCoordinator.StateListener { notifications += 1 }
        BookmarkTransferCoordinator.addStateListener(listener)
        try {
            assertTrue(BookmarkTransferCoordinator.begin(BookmarkTransferCoordinator.Operation.EXPORT))
            BookmarkTransferCoordinator.finish(BookmarkTransferCoordinator.Result.Exported(1, 0))
            assertEquals(1, notifications)
        } finally {
            BookmarkTransferCoordinator.removeStateListener(listener)
            BookmarkTransferCoordinator.consumeResult()
        }
    }

    private fun importedResult() = BookmarkTransferCoordinator.Result.Imported(
        // 最小统计足以验证 revision/通知边界，导入数字展示由 Settings 的资源契约另行覆盖。
        importedFolders = 0,
        reusedFolders = 0,
        importedBookmarks = 1,
        skippedDuplicates = 0,
        skippedInvalid = 0,
    )
}
