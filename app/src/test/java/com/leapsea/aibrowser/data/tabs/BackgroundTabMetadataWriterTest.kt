package com.leapsea.aibrowser.data.tabs

import com.leapsea.aibrowser.domain.tabs.BrowserTabGroupRecord
import com.leapsea.aibrowser.domain.tabs.BrowserTabPageMetadata
import com.leapsea.aibrowser.domain.tabs.BrowserTabRecord
import com.leapsea.aibrowser.domain.tabs.BrowserTabRepository
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Test

/** 后台元数据队列：同一 Tab 只写最新一条，失败不阻断其他 Tab。 */
class BackgroundTabMetadataWriterTest {
    // 执行器与仓储都是内存替身，不涉及 SQLite 或 Android 运行时。
    // 手动执行器让测试精确控制排空时机，验证合并发生在写库之前。
    private class ManualExecutor : Executor {
        val tasks = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) {
            tasks.addLast(command)
        }
        fun runAll() {
            while (tasks.isNotEmpty()) tasks.removeFirst().run()
        }
    }

    // 只关心元数据写入；其余仓储方法在本测试中不会被调用。
    private class RecordingRepository : BrowserTabRepository {
        val writes = mutableListOf<BrowserTabPageMetadata>()
        override fun updatePageMetadata(metadata: BrowserTabPageMetadata): Boolean {
            // 模拟单个 Tab 写库失败（例如该 Tab 已被删除）。
            if (metadata.tabId == "broken") error("storage failure")
            writes += metadata
            return true
        }
        override fun listGroups(): List<BrowserTabGroupRecord> = emptyList()
        override fun listTabs(): List<BrowserTabRecord> = emptyList()
        override fun saveGroup(group: BrowserTabGroupRecord) = Unit
        override fun saveTab(tab: BrowserTabRecord) = Unit
        override fun applyTabOrder(tabs: List<BrowserTabRecord>) = Unit
        override fun setActiveTab(tabId: String) = Unit
        override fun closeTabRecord(tabId: String, nextActiveTabId: String?) = Unit
        override fun deleteTab(tabId: String) = Unit
        override fun deleteGroup(groupId: String) = Unit
    }

    @Test
    fun `coalesces updates per tab and keeps writing after a failure`() {
        val executor = ManualExecutor()
        val repository = RecordingRepository()
        // 入队发生在“主线程”，写库只在手动执行排空任务时发生。
        val writer = BackgroundTabMetadataWriter(repository, executor)
        writer.enqueue(BrowserTabPageMetadata("a", "https://a.test/1", "1", 1L))
        writer.enqueue(BrowserTabPageMetadata("broken", "https://b.test/", null, 2L))
        // 同一 Tab 的第二次更新应覆盖第一次，只写最新值。
        writer.enqueue(BrowserTabPageMetadata("a", "https://a.test/2", "2", 3L))
        // 多次入队只安排一次排空任务。
        assertEquals(1, executor.tasks.size)
        executor.runAll()
        // 失败的 broken 不出现在记录中，但没有阻断 a 的写入。
        assertEquals(listOf(BrowserTabPageMetadata("a", "https://a.test/2", "2", 3L)), repository.writes)
        // 排空结束后再次入队，应重新安排一轮写入。
        writer.enqueue(BrowserTabPageMetadata("c", "https://c.test/", "c", 4L))
        executor.runAll()
        assertEquals("c", repository.writes.last().tabId)
    }
}
