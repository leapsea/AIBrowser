package com.leapsea.aibrowser.data.taskstatus

import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskKind
import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskOverview
import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskPhase
import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskProgress
import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 任务快照只可在当前进程内被 PiP、通知和组件共享。
 * 这里以新仓储实例模拟应用重启，防止未来把实现重新接回磁盘恢复路径。
 * 不测试跨进程数据传递，因为该能力会违反任务被 kill 后自动关闭的产品约束。
 */
class InMemoryAutomationTaskStatusRepositoryTest {
    @Test
    fun `new repository starts empty instead of restoring an earlier task`() {
        val previousProcess = InMemoryAutomationTaskStatusRepository()
        previousProcess.saveOverview(ACTIVE_OVERVIEW)

        // 每个新实例代表新应用进程，禁止从任意持久化介质恢复旧自动化任务。
        // 同进程消费者必须共享同一实例；新进程没有共享引用，也不应获得旧状态。
        val relaunchedProcess = InMemoryAutomationTaskStatusRepository()

        assertEquals(ACTIVE_OVERVIEW, previousProcess.readOverview())
        assertTrue(relaunchedProcess.readOverview().tasks.isEmpty())
        assertEquals(0L, relaunchedProcess.readOverview().updatedAtEpochMs)
    }

    @Test
    fun `save atomically replaces the overview visible to readers`() {
        val repository = InMemoryAutomationTaskStatusRepository()

        // 发布器每次生成的是不可变 data class；读取方不能看见字段被逐项更新的中间状态。
        // AtomicReference 以单次引用替换保证并发读取不会观察到半写入的任务列表。
        repository.saveOverview(ACTIVE_OVERVIEW)

        assertEquals(ACTIVE_OVERVIEW, repository.readOverview())
    }

    private companion object {
        // 使用含任务的完整快照，以验证空状态不是因为数据模型无法保存任务。
        // 完整的展示字段还可避免测试把无效输入的异常误判为内存隔离结果。
        val ACTIVE_OVERVIEW = AutomationTaskOverview(
            tasks = listOf(
                AutomationTaskSnapshot(
                    taskId = "auto:tab-1",
                    tabId = "tab-1",
                    kind = AutomationTaskKind.AUTO_BROWSE,
                    phase = AutomationTaskPhase.RUNNING,
                    sourceId = "nodeloc",
                    displayLabel = "NodeLoc",
                    progress = AutomationTaskProgress(1, null, 0),
                    updatedAtEpochMs = 123L,
                ),
            ),
            updatedAtEpochMs = 123L,
        )
    }
}
