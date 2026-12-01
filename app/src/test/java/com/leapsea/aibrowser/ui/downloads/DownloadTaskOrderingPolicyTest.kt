package com.leapsea.aibrowser.ui.downloads

import com.leapsea.aibrowser.domain.download.DownloadActiveSortOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 下载进度高频更新时，活动列表的视觉顺序必须稳定。
 * 行顺序与 Adapter 生命周期分别验证，防止只修复其中一层后仍有滚动跳动。
 */
class DownloadTaskOrderingPolicyTest {

    @Test
    fun `progress timestamp changes do not reorder running tasks`() {
        val older = row("older", "RUNNING", createdAt = 10, updatedAt = 9_000)
        val newer = row("newer", "RUNNING", createdAt = 20, updatedAt = 100)

        // updatedAt 反向变化模拟两个 Worker 轮流上报，顺序仍只由创建时间决定。
        assertEquals(
            listOf("newer", "older"),
            DownloadTaskOrderingPolicy.sortActive(
                listOf(older, newer),
                DownloadActiveSortOrder.RUNNING_FIRST,
            ).map(DownloadTaskRow::taskId),
        )
    }

    @Test
    fun `configured running and queued grouping remains effective`() {
        val queued = row("queued", "QUEUED", createdAt = 30, updatedAt = 30)
        val running = row("running", "RUNNING", createdAt = 10, updatedAt = 10)

        // 稳定键只替换组内排序，不改变用户选择的组优先级。
        assertEquals(
            listOf("running", "queued"),
            DownloadTaskOrderingPolicy.sortActive(
                listOf(queued, running),
                DownloadActiveSortOrder.RUNNING_FIRST,
            ).map(DownloadTaskRow::taskId),
        )
        assertEquals(
            listOf("queued", "running"),
            DownloadTaskOrderingPolicy.sortActive(
                listOf(queued, running),
                DownloadActiveSortOrder.QUEUED_FIRST,
            ).map(DownloadTaskRow::taskId),
        )
    }

    @Test
    fun `progress refresh reuses the existing list adapter`() {
        val source = source("ui/downloads/DownloadManagementActivity.kt")
        val render = source.substringAfter("private fun render(state: DownloadManagementState)")
            .substringBefore("private inner class TaskAdapter")

        // Adapter 只在 onCreate 绑定一次，render 不能重置 ListView 的滚动位置。
        assertTrue(source.contains("list.adapter = taskAdapter"))
        assertTrue(render.contains("taskAdapter.submitRows(state.visibleRows)"))
        assertFalse(render.contains("list.adapter ="))
    }

    private fun row(
        id: String,
        status: String,
        createdAt: Long,
        updatedAt: Long,
    ): DownloadTaskRow = DownloadTaskRow(
        // 只填充排序合同所需字段，其余进度属性保持中性值。
        taskId = id,
        status = status,
        displayName = id,
        mimeType = null,
        bytesDownloaded = 0,
        totalBytes = 100,
        partialPossible = false,
        bytesPerSecond = 0,
        etaSeconds = -1,
        segmentBytes = longArrayOf(),
        activeConnections = 0,
        downloadMode = null,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )

    private fun source(relativePath: String): String =
        // 同时兼容从仓库根目录或 app 模块目录执行测试。
        listOf(File("src/main/java/com/leapsea/aibrowser/$relativePath"), File("app/src/main/java/com/leapsea/aibrowser/$relativePath"))
            .firstOrNull(File::isFile)?.readText() ?: error("Missing $relativePath")
}
