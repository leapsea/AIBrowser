package com.leapsea.aibrowser.automation.checkin

import com.leapsea.aibrowser.domain.checkin.SiteCheckInPhase
import com.leapsea.aibrowser.domain.checkin.SiteCheckInResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Coordinator 测试使用不自动完成的 fake Executor，
 * 以可控方式模拟异步 WebView 回调、断网和旧 requestId 迟到。
 * 契约优先保护 at-most-once：故障时允许本次漏签，不允许自动重放。
 * 终态矩阵覆盖成功、已签到、页面错误、断网、删组和用户取消。
 * 安全边界测试将 Executor 次数固定在 boundary 前为零、boundary 后为一。
 * 重复完成测试同时保护 finish 幂等性和自动浏览 continuation exactly-once。
 * 旧 callback 测试在第二个 request 活跃时注入第一个结果，防止时序回归。
 * 网络恢复后不再调用 request，用以确认 Coordinator 不具备自动恢复通道。
 * group 缺失在 requestId 创建前失败，确保不会为无效 Profile 创建 WebView。
 */
class SiteCheckInCoordinatorTest {
    @Test
    fun `immediate network rejection retains page source without creating a recoverable task`() {
        val coordinator = testSiteCheckInCoordinator(networkAvailable = { false })
        // 启动门失败没有 requestId，但来源仍要留给当前 Tab 展示明确的网络终态。
        assertNull(
            coordinator.request(
                targetGroupId = "group-a",
                sourceTabId = "tab-1",
                sourcePageUrl = "https://www.nodeloc.com/latest",
            ),
        )
        val state = coordinator.currentState()
        assertFalse(state.active)
        assertEquals(SiteCheckInResult.NETWORK_UNAVAILABLE, state.result)
        // OFF 仅为结果投影，source 不包含恢复命令也不能让 Coordinator 自动重试。
        // source URL 只供当前进程的页面 UI 归属，不进入偏好、结果记录或冷启动恢复。
        assertEquals("tab-1", state.sourceTabId)
        assertEquals("https://www.nodeloc.com/latest", state.sourcePageUrl)
    }

    @Test
    fun `source tab and page remain attributable until the one shot task finishes`() {
        val executor = HoldingCheckInExecutor()
        val coordinator = testSiteCheckInCoordinator(executor = executor)
        // 来源只用于 Browser 的页面级撤销，不能改变 Executor 绑定的 group-a Profile。
        val requestId = requireNotNull(
            coordinator.request(
                targetGroupId = "group-a",
                sourceTabId = "tab-7",
                sourcePageUrl = "https://www.nodeloc.com/latest",
            ),
        )

        assertEquals("tab-7", coordinator.currentState().sourceTabId)
        // 活跃请求同样只携带展示归属，Executor 仍只接收 group-a 作为隔离 Profile 身份。
        assertEquals("https://www.nodeloc.com/latest", coordinator.currentState().sourcePageUrl)
        executor.callback?.onFinished(requestId, SiteCheckInResult.SUCCESS)
        // OFF 仍保留来源以解释本次终态，但 Coordinator 不会据此重放任务。
        assertEquals("tab-7", coordinator.currentState().sourceTabId)
    }

    @Test
    fun `one request executes once and every result turns task off`() {
        val executor = HoldingCheckInExecutor()
        val coordinator = testSiteCheckInCoordinator(executor = executor)
        // 第二次 request 发生在首个终态之前，必须被拒绝且不调用 Executor。

        val requestId = coordinator.request("group-a")
        assertNotNull(requestId)
        assertEquals(1, executor.executeCount)
        // active 状态下的第二次请求没有 requestId，也不应覆盖首请求状态。
        assertNull(coordinator.request("group-a"))

        executor.callback?.onFinished(requireNotNull(requestId), SiteCheckInResult.SUCCESS)

        // OFF 保留最近结果用于解释，但 active=false 阻止旧 callback 再进入执行路径。
        assertFalse(coordinator.currentState().active)
        assertEquals(SiteCheckInPhase.OFF, coordinator.currentState().phase)
        assertEquals(SiteCheckInResult.SUCCESS, coordinator.currentState().result)
        assertEquals(1, executor.executeCount)
    }

    @Test
    fun `all executor terminal results are final and never schedule another execution`() {
        SiteCheckInResult.entries.forEach { result ->
            val executor = HoldingCheckInExecutor()
            val coordinator = testSiteCheckInCoordinator(executor = executor)
            val requestId = requireNotNull(coordinator.request("group-a"))
            // 每个终态用独立 Coordinator，防止上一次 result 影响当次断言。

            executor.callback?.onFinished(requestId, result)

            // 不同失败结果共享同一 OFF 语义，防止某个结果偷偷建立 fallback 分支。
            assertEquals("result=$result", SiteCheckInPhase.OFF, coordinator.currentState().phase)
            assertEquals("result=$result", result, coordinator.currentState().result)
            // 终态不返还给 Handler 或 boundary 任何重试责任，执行次数必须保持为一。
            assertEquals("result=$result", 1, executor.executeCount)
        }
    }

    @Test
    fun `same group waits while topic is busy then resumes continuation exactly once`() {
        val boundary = GroupAutomationBoundary()
        val executor = HoldingCheckInExecutor()
        val coordinator = testSiteCheckInCoordinator(executor, boundary)
        var continuationRuns = 0
        boundary.enterExclusiveSection("group-a", "auto-tab") {}
        // 请求与帖子使用同 group，Executor 在 leaveAtSafeBoundary 前必须保持零次。

        val requestId = requireNotNull(coordinator.request("group-a"))
        assertEquals(SiteCheckInPhase.PENDING_BOUNDARY, coordinator.currentState().phase)
        assertEquals(0, executor.executeCount)

        boundary.leaveAtSafeBoundary("group-a", "auto-tab") { continuationRuns += 1 }
        // boundary 已启动 Executor，原帖子续作仍必须等该动作终态。
        assertEquals(1, executor.executeCount)
        assertEquals(SiteCheckInPhase.PREPARING, coordinator.currentState().phase)
        executor.callback?.onFinished(requestId, SiteCheckInResult.ALREADY_CHECKED_IN)
        // 重复终态回调验证 finish(requestId) 幂等且 continuation exactly-once。
        executor.callback?.onFinished(requestId, SiteCheckInResult.SCRIPT_ERROR)

        assertEquals(1, continuationRuns)
        assertEquals(SiteCheckInResult.ALREADY_CHECKED_IN, coordinator.currentState().result)
    }

    @Test
    fun `old callback cannot finish a later request`() {
        val executor = HoldingCheckInExecutor()
        val coordinator = testSiteCheckInCoordinator(executor = executor)
        val firstId = requireNotNull(coordinator.request("group-a"))
        val oldCallback = requireNotNull(executor.callback)
        // 保留第一个 callback，再创建第二个 request 来模拟 Chromium 迟到回调。
        oldCallback.onFinished(firstId, SiteCheckInResult.BUTTON_NOT_FOUND)
        val secondId = requireNotNull(coordinator.request("group-a"))

        oldCallback.onFinished(firstId, SiteCheckInResult.SUCCESS)

        // 旧 requestId 与当前状态不匹配，因此结果和 active 标志都保持第二次请求。
        assertTrue(coordinator.currentState().active)
        assertEquals(secondId, coordinator.currentState().requestId)
        assertNull(coordinator.currentState().result)
    }

    @Test
    fun `network loss finishes without recovery replay`() {
        var networkAvailable = true
        val executor = HoldingCheckInExecutor()
        val coordinator = testSiteCheckInCoordinator(
            executor = executor,
            networkAvailable = { networkAvailable },
        )
        val requestId = requireNotNull(coordinator.request("group-a"))

        networkAvailable = false
        // 网络恢复只改变下一次用户请求的启动门，不能复活本请求。
        coordinator.onNetworkUnavailable()
        networkAvailable = true

        // networkAvailable 恢复本身不经过 request API，所以 Executor 次数不能增加。
        assertFalse(coordinator.currentState().active)
        assertEquals(SiteCheckInResult.NETWORK_UNAVAILABLE, coordinator.currentState().result)
        assertEquals(listOf(requestId), executor.cancelledRequestIds)
        // 恢复网络只允许未来显式 request，不改变本次 Executor 调用记录。
        assertEquals(1, executor.executeCount)
    }

    @Test
    fun `removed group fails before execution and remains off`() {
        val executor = HoldingCheckInExecutor()
        val coordinator = testSiteCheckInCoordinator(
            executor = executor,
            groupExists = { false },
        )
        // group 在创建 requestId 之前就不存在，因此返回 null 且不占用 Executor。

        assertNull(coordinator.request("removed-group"))
        assertFalse(coordinator.currentState().active)
        assertEquals(SiteCheckInResult.TARGET_GROUP_REMOVED, coordinator.currentState().result)
        // 即时失败没有取得 boundary，也不存在可被恢复的 requestId。
        assertEquals(0, executor.executeCount)
    }

    @Test
    fun `pause all order cancels pending request before auto browse abandons group`() {
        val boundary = GroupAutomationBoundary()
        val executor = HoldingCheckInExecutor()
        val coordinator = testSiteCheckInCoordinator(executor, boundary)
        boundary.enterExclusiveSection("group-a", "auto-tab") {}
        requireNotNull(coordinator.request("group-a"))

        // Service 必须保持这个顺序：先 cancel 移除 pending action，再 abandon 释放自动浏览所有权。
        // 若顺序反转，abandon 会同步启动 Executor，随后 cancel 已无法满足“从未执行”。
        coordinator.cancel()
        boundary.abandonExclusiveSection("group-a", "auto-tab")

        assertEquals(0, executor.executeCount)
        assertEquals(SiteCheckInResult.USER_CANCELLED, coordinator.currentState().result)
        assertFalse(boundary.isGroupBusy("group-a"))
    }

    @Test
    fun `cancelled action first request releases waiting topic exactly once`() {
        val boundary = GroupAutomationBoundary()
        val executor = HoldingCheckInExecutor()
        val coordinator = testSiteCheckInCoordinator(executor, boundary)
        val requestId = requireNotNull(coordinator.request("group-a"))
        var topicStarts = 0
        boundary.enterExclusiveSection("group-a", "auto-tab") { topicStarts += 1 }
        // 运行中的签到取消会先销毁 Executor，再通过 completion 把 group 所有权交给帖子。

        coordinator.cancel()
        executor.callback?.onFinished(requestId, SiteCheckInResult.SUCCESS)

        // cancel 已固定 USER_CANCELLED；随后 Executor 的迟到成功不能覆盖终态。
        assertEquals(1, topicStarts)
        assertEquals(SiteCheckInResult.USER_CANCELLED, coordinator.currentState().result)
        assertTrue(boundary.isGroupBusy("group-a"))
    }

    @Test
    fun `throwing listener cannot block terminal delivery or boundary continuation`() {
        val boundary = GroupAutomationBoundary()
        val executor = HoldingCheckInExecutor()
        val coordinator = testSiteCheckInCoordinator(executor, boundary)
        var countingListenerCalls = 0
        var continuationRuns = 0
        boundary.enterExclusiveSection("group-a", "auto-tab") {}
        // 故障监听器先注册，确保 counting listener 和 completion 位于它之后。
        coordinator.addListener { throw IllegalStateException("listener-private-data") }
        // counting listener 后注册，证明异常是逐监听器隔离而非终止整个循环。
        coordinator.addListener { countingListenerCalls += 1 }
        val requestId = requireNotNull(coordinator.request("group-a"))
        boundary.leaveAtSafeBoundary("group-a", "auto-tab") { continuationRuns += 1 }

        executor.callback?.onFinished(requestId, SiteCheckInResult.SUCCESS)
        // 迟到终态再次进入 finish，但 OFF 状态必须阻止重复通知和 continuation。
        executor.callback?.onFinished(requestId, SiteCheckInResult.SCRIPT_ERROR)

        assertEquals(SiteCheckInPhase.OFF, coordinator.currentState().phase)
        assertEquals(SiteCheckInResult.SUCCESS, coordinator.currentState().result)
        // initial、PENDING、PREPARING、OFF 四个快照都越过 throwing listener。
        assertEquals(4, countingListenerCalls)
        assertEquals(1, continuationRuns)
    }

    @Test
    fun `unsupported multi profile makes another group topic wait for running check in`() {
        val boundary = GroupAutomationBoundary()
        val policy = GroupProfileBoundaryKeyPolicy(multiProfileSupported = false)
        val executor = HoldingCheckInExecutor()
        val coordinator = testSiteCheckInCoordinator(
            executor = executor,
            boundary = boundary,
            boundaryGroupKey = policy::resolve,
        )
        val requestId = requireNotNull(coordinator.request("group-a"))
        var topicStarts = 0
        // policy 输出共享键，boundary 因而能观察 group-a 正在运行的 action。
        // group-b 虽是不同逻辑分组，但 unsupported 环境实际共享 group-a 的系统 Profile。
        val enteredNow = boundary.enterExclusiveSection(policy.resolve("group-b"), "auto-tab-b") {
            topicStarts += 1
        }

        assertFalse(enteredNow)
        assertEquals(0, topicStarts)
        // Executor 仍必须收到真实 group-a，不能把共享边界键误当成 Profile 名传入。
        assertEquals("group-a", executor.request?.targetGroupId)
        executor.callback?.onFinished(requestId, SiteCheckInResult.SUCCESS)
        assertEquals(1, topicStarts)
    }

    @Test
    fun `supported multi profile keeps different groups concurrent`() {
        val boundary = GroupAutomationBoundary()
        val policy = GroupProfileBoundaryKeyPolicy(multiProfileSupported = true)
        val executor = HoldingCheckInExecutor()
        val coordinator = testSiteCheckInCoordinator(
            executor = executor,
            boundary = boundary,
            boundaryGroupKey = policy::resolve,
        )
        requireNotNull(coordinator.request("group-a"))
        var topicStarts = 0
        // supported policy 保留 groupId，两个实际 Profile 从边界键起就独立。
        // MULTI_PROFILE 已提供独立 Cookie/存储，group-b 不应被 group-a 全局阻塞。
        val enteredNow = boundary.enterExclusiveSection(policy.resolve("group-b"), "auto-tab-b") {
            topicStarts += 1
        }

        assertTrue(enteredNow)
        assertEquals(1, topicStarts)
    }
}
