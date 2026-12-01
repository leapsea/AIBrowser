package com.leapsea.aibrowser.ui.checkin

import com.leapsea.aibrowser.domain.checkin.SiteCheckInPhase
import com.leapsea.aibrowser.domain.checkin.SiteCheckInResult
import com.leapsea.aibrowser.domain.checkin.SiteCheckInState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckInToastEventPolicyTest {
    // 首次监听回放仅建立快照，防止打开浏览器时把旧任务状态误读为刚发生的提示。
    @Test
    fun `state events suppress initial replay and dedupe identical phase`() {
        val policy = CheckInToastEventPolicy()
        val pending = SiteCheckInState(requestId = "r1", phase = SiteCheckInPhase.PENDING_BOUNDARY)

        assertFalse(policy.shouldShowState(pending))
        // Listener 可能重复投递或回放完全相同的快照，重复调用不应堆积长 Toast。
        assertFalse(policy.shouldShowState(pending))
        // 同一 request 的阶段推进才是新的用户可见事件。
        assertTrue(policy.shouldShowState(pending.copy(phase = SiteCheckInPhase.EXECUTING)))
    }

    @Test
    fun `terminal and busy keys notify once then release after task ends`() {
        val policy = CheckInToastEventPolicy()
        policy.shouldShowState(SiteCheckInState())
        // 空闲初始态不会提示，随后第一个明确终态才应成为反馈事件。
        // requestId 缺失的即时失败仍使用时间和来源组成键，避免多个失败互相吞掉。
        assertTrue(policy.shouldShowState(SiteCheckInState(
            phase = SiteCheckInPhase.OFF,
            result = SiteCheckInResult.NETWORK_UNAVAILABLE,
            sourceTabId = "tab-a",
            updatedAtEpochMs = 1L,
        )))
        assertTrue(policy.shouldShowBusy("r2", "tab-b"))
        // 同一观察 Tab 反复 render 只保留一次占用提示，直到任务结束清空键。
        assertFalse(policy.shouldShowBusy("r2", "tab-b"))
        policy.clearBusy()
        // clearBusy 只释放已结束任务的同一键；下一次同 request 的重新观察仍可提示。
        assertTrue(policy.shouldShowBusy("r2", "tab-b"))
    }

    @Test
    fun `hydrated busy state is silent but a later tab context can notify`() {
        val policy = CheckInToastEventPolicy()
        // 监听器注册前已运行的任务先 prime，首个渲染不应产生补播 Toast。
        policy.primeBusy("r2", "tab-a")
        assertFalse(policy.shouldShowBusy("r2", "tab-a"))
        // 用户随后打开另一 NodeLoc Tab 时属于新的观察上下文，可以获得一次占用说明。
        assertTrue(policy.shouldShowBusy("r2", "tab-b"))
    }
}
