package com.leapsea.aibrowser.automation.checkin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 这些测试不引用签到类型，用以保证 boundary 仍是通用调度契约。
 * 关键不变式是：同 group 不抢占、不同 group 可并行、
 * 宿主重复 completion 不能让原续作重复执行。
 * 取消测试则保证未获得边界的动作不会在之后意外复活。
 */
class GroupAutomationBoundaryTest {
    @Test
    fun `same group action waits for safe boundary and continuation runs once`() {
        val boundary = GroupAutomationBoundary()
        var actionCompletion: (() -> Unit)? = null
        var actionRuns = 0
        var continuationRuns = 0
        // busyOwner 代表帖子已经进入不可中断区，此后同组 action 只能成为 pending。
        boundary.enterExclusiveSection("group-a", "auto-tab") {}
        // 先占用 group 再提交，模拟用户在帖子停留中开启一次任务。

        val submission = boundary.submitOnce("action-1", "group-a") { completion ->
            actionRuns += 1
            actionCompletion = completion
        }

        assertEquals(GroupAutomationBoundary.Submission.QUEUED, submission)
        // 仅提交不能改变原 continuation，直到 owner 显式交出 safe boundary。
        assertEquals(0, actionRuns)
        boundary.leaveAtSafeBoundary("group-a", "auto-tab") { continuationRuns += 1 }
        assertEquals(1, actionRuns)
        assertEquals(0, continuationRuns)

        // 外部宿主即使错误回调两次，也不得把下一帖启动两次。
        actionCompletion?.invoke()
        actionCompletion?.invoke()
        assertEquals(1, continuationRuns)
        assertFalse(boundary.isGroupBusy("group-a"))
    }

    @Test
    fun `different group action starts without interrupting busy group`() {
        val boundary = GroupAutomationBoundary()
        var executed = false
        // 测试保持 group-a 不释放，若实现误用全局锁，group-b 将无法同步执行。
        boundary.enterExclusiveSection("group-a", "auto-tab") {}
        // group-b 没有共享 group-a 的 Profile 和不可中断段，不应被全局串行化。

        val submission = boundary.submitOnce("action-1", "group-b") { completion ->
            executed = true
            completion()
        }

        assertEquals(GroupAutomationBoundary.Submission.STARTED, submission)
        // group-b 同步完成也不能释放或改写 group-a 的 busyOwner。
        assertTrue(executed)
        assertTrue(boundary.isGroupBusy("group-a"))
    }

    @Test
    fun `cancelled pending action never executes`() {
        val boundary = GroupAutomationBoundary()
        var executed = false
        // pending action 尚未取得 Profile，取消不需要调用它的 completion。
        boundary.enterExclusiveSection("group-a", "auto-tab") {}
        boundary.submitOnce("action-1", "group-a") { executed = true }
        // 取消发生在 safe boundary 之前，因此不存在需要释放的原续作。

        assertTrue(boundary.cancelPending("action-1"))
        // 被移除的 actionId 不再由 leave 获取，因此 action lambda 永远不执行。
        boundary.leaveAtSafeBoundary("group-a", "auto-tab") {}

        assertFalse(executed)
    }

    @Test
    fun `action first blocks same group topic entry until action completes`() {
        val boundary = GroupAutomationBoundary()
        var actionCompletion: (() -> Unit)? = null
        var topicStarts = 0
        var topicContinuation = 0
        boundary.submitOnce("action-1", "group-a") { completion -> actionCompletion = completion }

        // action 已运行时，enter 返回 false 且不得提前调用帖子入口。
        val enteredNow = boundary.enterExclusiveSection("group-a", "auto-tab") { topicStarts += 1 }

        assertFalse(enteredNow)
        assertEquals(0, topicStarts)
        actionCompletion?.invoke()
        actionCompletion?.invoke()
        // 重复 completion 既不能重复进入，也不能丢失已经转交的 busy ownership。
        assertEquals(1, topicStarts)
        assertTrue(boundary.isGroupBusy("group-a"))
        // action 完成后所有权已原子交给帖子，因此 leave 才能继续下一阶段。
        boundary.leaveAtSafeBoundary("group-a", "auto-tab") { topicContinuation += 1 }
        assertEquals(1, topicContinuation)
    }

    @Test
    fun `waiting topic takes ownership before a later same group action`() {
        val boundary = GroupAutomationBoundary()
        var firstCompletion: (() -> Unit)? = null
        var topicStarts = 0
        var laterActionStarts = 0
        boundary.submitOnce("action-1", "group-a") { completion -> firstCompletion = completion }
        boundary.enterExclusiveSection("group-a", "auto-tab") { topicStarts += 1 }
        // 后提交动作必须等帖子下一个安全边界，不能越过已经排队的 exclusive entry。
        boundary.submitOnce("action-2", "group-a") { completion ->
            laterActionStarts += 1
            completion()
        }

        firstCompletion?.invoke()

        // ownership 转交与入口回调是一个 handoff，中间不能启动 action-2。
        assertEquals(1, topicStarts)
        assertEquals(0, laterActionStarts)
        // 第二个 action 只有在帖子主动交出 safe boundary 后才可获得同一 group。
        boundary.leaveAtSafeBoundary("group-a", "auto-tab") {}
        assertEquals(1, laterActionStarts)
    }

    @Test
    fun `action in one group does not delay topic entry in another group`() {
        val boundary = GroupAutomationBoundary()
        var enteredOtherGroup = 0
        // 故意不完成 group-a action，证明并行性来自 group 身份而非回调时序。
        boundary.submitOnce("action-1", "group-a") { }

        val enteredNow = boundary.enterExclusiveSection("group-b", "auto-tab-b") {
            enteredOtherGroup += 1
        }

        assertTrue(enteredNow)
        assertEquals(1, enteredOtherGroup)
        // group-a action 未完成不影响 group-b 的独立 ownership。
        assertTrue(boundary.isGroupBusy("group-b"))
    }

    @Test
    fun `stopping a topic while waiting for action cancels entry without cancelling action`() {
        val boundary = GroupAutomationBoundary()
        var actionCompletion: (() -> Unit)? = null
        var topicStarts = 0
        boundary.submitOnce("action-1", "group-a") { completion -> actionCompletion = completion }
        boundary.enterExclusiveSection("group-a", "auto-tab") { topicStarts += 1 }

        // abandon 只撤销等待许可；已运行 action 的 completion 仍应能正常收尾。
        boundary.abandonExclusiveSection("group-a", "auto-tab")
        actionCompletion?.invoke()

        // 迟到 completion 只清理 action 状态，不得复活已停止的帖子入口。
        assertEquals(0, topicStarts)
        assertFalse(boundary.isGroupBusy("group-a"))
    }
}
