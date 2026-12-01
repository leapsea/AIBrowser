package com.leapsea.aibrowser.automation.taskstatus

import com.leapsea.aibrowser.automation.AutomationSessionCoordinator
import com.leapsea.aibrowser.automation.autobrowse.AutoBrowseCoordinator
import com.leapsea.aibrowser.automation.checkin.HoldingCheckInExecutor
import com.leapsea.aibrowser.automation.checkin.testSiteCheckInCoordinator
import com.leapsea.aibrowser.domain.automation.AutomationRepository
import com.leapsea.aibrowser.domain.automation.AutomationRule
import com.leapsea.aibrowser.domain.automation.RuleStep
import com.leapsea.aibrowser.domain.automation.RuleSubscription
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseMessage
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseQueueItem
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseStatus
import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskKind
import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskOverview
import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskStatusRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationTaskStatusPublisherTest {
    @Test
    fun `publishes auto browse as primary and preserves parallel rules`() {
        val automationRepository = FakeAutomationRepository()
        val sessions = AutomationSessionCoordinator()
        val autoBrowse = AutoBrowseCoordinator()
        val checkIn = testSiteCheckInCoordinator()
        val snapshots = FakeSnapshotRepository()
        val publisher = AutomationTaskStatusPublisher(
            sessions,
            autoBrowse,
            checkIn,
            automationRepository,
            snapshots,
        )
        publisher.start()

        sessions.attachBrowser("rule-tab")
        sessions.start("rule-tab", TEST_RULE.id, "https://example.com")
        sessions.checkpoint("rule-tab", 1, "https://example.com", "done")
        autoBrowse.start("auto-tab", "nodeloc", AutoBrowseMessage.WaitingForListReady)
        autoBrowse.beginTopicReading("topic-id", "private title", 60_000L)
        autoBrowse.update(
            status = AutoBrowseStatus.READING_TOPIC,
            message = AutoBrowseMessage.ReadingTopic("private title", 60),
            currentTopicTitle = "private title",
            visitedCount = 4,
            restrictedCount = 2,
        )
        autoBrowse.replaceUpcomingTopics(
            listOf(AutoBrowseQueueItem("queued-id", "secret queue entry"))
        )

        val overview = publisher.currentOverview()
        assertEquals(2, overview.activeTaskCount)
        assertEquals(AutomationTaskKind.AUTO_BROWSE, overview.primaryTask()?.kind)
        assertEquals("NodeLoc", overview.primaryTask()?.displayLabel)
        assertEquals(4, overview.primaryTask()?.progress?.completedUnits)
        assertEquals(2, overview.primaryTask()?.progress?.skippedUnits)
        assertTrue(overview.primaryTask()?.currentStepDeadlineAtMonotonicNanos != null)
        // 帖子标题作为动态状态消息是允许公开展示的事实，不属于 URL 或敏感内容。
        assertTrue(snapshots.encodedText().contains("private title"))
        assertFalse(snapshots.encodedText().contains("secret queue entry"))
        val ruleTask = overview.tasks.single { it.kind == AutomationTaskKind.STRUCTURED_RULE }
        assertEquals(1, ruleTask.progress.completedUnits)
        assertEquals(2, ruleTask.progress.totalUnits)
    }

    @Test
    fun `clears snapshot after every task stops`() {
        val automationRepository = FakeAutomationRepository()
        val sessions = AutomationSessionCoordinator()
        val autoBrowse = AutoBrowseCoordinator()
        val checkIn = testSiteCheckInCoordinator()
        val snapshots = FakeSnapshotRepository()
        val publisher = AutomationTaskStatusPublisher(
            sessions,
            autoBrowse,
            checkIn,
            automationRepository,
            snapshots,
        )
        publisher.start()
        sessions.start("rule-tab", TEST_RULE.id, "https://example.com")
        autoBrowse.start("auto-tab", "nodeloc", AutoBrowseMessage.WaitingForListReady)

        sessions.pauseAll()
        autoBrowse.stop()

        assertTrue(publisher.currentOverview().tasks.isEmpty())
        assertTrue(snapshots.readOverview().tasks.isEmpty())
    }

    /**
     * Publisher 只传递会话起点，不主动按秒更新；PiP 依据该事实在本地重算可见时长。
     * 规则任务的 null 断言可阻止字段扩散为所有任务的伪通用时钟。
     */
    @Test
    fun `projects monotonic start only for active auto browse task`() {
        val sessions = AutomationSessionCoordinator()
        val autoBrowse = AutoBrowseCoordinator(monotonicNowNanos = { 42L })
        val publisher = AutomationTaskStatusPublisher(
            sessions,
            autoBrowse,
            testSiteCheckInCoordinator(),
            FakeAutomationRepository(),
            FakeSnapshotRepository(),
        )
        publisher.start()

        // 起点只服务当前自动浏览会话，规则任务不得意外获得运行时长事实。
        sessions.start("rule-tab", TEST_RULE.id, "https://example.com")
        autoBrowse.start("auto-tab", "nodeloc", AutoBrowseMessage.WaitingForListReady)
        autoBrowse.beginTopicReading("topic-id", "Topic", 60_000L)

        val tasks = publisher.currentOverview().tasks
        assertEquals(42L, tasks.single { it.kind == AutomationTaskKind.AUTO_BROWSE }.startedAtMonotonicNanos)
        assertEquals(
            60_000_000_042L,
            tasks.single { it.kind == AutomationTaskKind.AUTO_BROWSE }.currentStepDeadlineAtMonotonicNanos,
        )
        assertEquals(null, tasks.single { it.kind == AutomationTaskKind.STRUCTURED_RULE }.startedAtMonotonicNanos)
        assertEquals(
            null,
            tasks.single { it.kind == AutomationTaskKind.STRUCTURED_RULE }.currentStepDeadlineAtMonotonicNanos,
        )
    }

    @Test
    fun `publisher ignores a preloaded snapshot until live coordinators publish`() {
        val automationRepository = FakeAutomationRepository()
        // 模拟旧版本遗留的磁盘快照；新发布器不得把它解释为运行中的任务。
        // 它不依赖损坏数据的容错逻辑，而是验证有效旧数据同样不能被恢复。
        val snapshots = FakeSnapshotRepository().apply { saveOverview(PRELOADED_OVERVIEW) }
        val publisher = AutomationTaskStatusPublisher(
            AutomationSessionCoordinator(),
            AutoBrowseCoordinator(),
            testSiteCheckInCoordinator(),
            automationRepository,
            snapshots,
        )

        // 冷启动没有运行中的 Coordinator 任务时，展示层必须为空，而不是显示旧会话。
        // 首次 publish 同时覆盖 fake 的预置值，防止后续消费者继续读到陈旧状态。
        // 这也约束首次空快照不能因去重而跳过仓储写入。
        assertTrue(publisher.currentOverview().tasks.isEmpty())
        assertTrue(snapshots.readOverview().tasks.isEmpty())
    }

    @Test
    fun `publishes active check in as a separate group scoped task then removes it`() {
        val automationRepository = FakeAutomationRepository()
        val executor = HoldingCheckInExecutor()
        val checkIn = testSiteCheckInCoordinator(executor = executor)
        val publisher = AutomationTaskStatusPublisher(
            AutomationSessionCoordinator(),
            AutoBrowseCoordinator(),
            checkIn,
            automationRepository,
            FakeSnapshotRepository(),
        )
        publisher.start()

        // group/Profile ID 只占用既有脱敏槽位，快照不得包含入口 URL 或页面内容。
        // requestId 仅用于驱动 fake 终态，不应成为新的用户可见详情字段。
        val requestId = requireNotNull(checkIn.request("group-profile-1"))
        val task = publisher.currentOverview().tasks.single()

        // 独立 kind 防止签到被 AUTO_BROWSE 的停止和展示生命周期误处理。
        assertEquals(AutomationTaskKind.SITE_CHECK_IN, task.kind)
        // v1 tabId 字段仅作展示槽位，这里的值必须保留 group/Profile 身份。
        assertEquals("group-profile-1", task.tabId)
        // 一次签到没有可推断百分比，null 可阻止 PiP/Widget 展示空的 0/1 进度。
        assertEquals(null, task.progress.totalUnits)
        // null 表示未知总量而非零进度，展示层不应构造虚假的百分比或 0/1 条目。
        executor.callback?.onFinished(
            requestId,
            com.leapsea.aibrowser.domain.checkin.SiteCheckInResult.SUCCESS,
        )
        // 任意终态都从 active overview 移除，不持久化为可恢复的公开动作。
        assertTrue(publisher.currentOverview().tasks.isEmpty())
    }

}

private val TEST_RULE = AutomationRule(
    id = "rule",
    name = "Example rule",
    version = 1,
    enabled = true,
    sourceUrl = null,
    hostPattern = "example.com",
    intent = null,
    steps = listOf(RuleStep.Wait(1_000), RuleStep.ExtractText("h1", "title")),
)

private val PRELOADED_OVERVIEW = AutomationTaskOverview(
    // 有效的历史任务数据可避免测试仅验证了损坏快照的降级路径。
    // 状态字段完整后，失败只能归因于错误恢复，而非模型校验拒绝了快照。
    tasks = listOf(
        com.leapsea.aibrowser.domain.taskstatus.AutomationTaskSnapshot(
            taskId = "auto:old-tab",
            tabId = "old-tab",
            kind = AutomationTaskKind.AUTO_BROWSE,
            phase = com.leapsea.aibrowser.domain.taskstatus.AutomationTaskPhase.RUNNING,
            sourceId = "nodeloc",
            displayLabel = "NodeLoc",
            progress = com.leapsea.aibrowser.domain.taskstatus.AutomationTaskProgress(2, null, 0),
            updatedAtEpochMs = 1L,
        ),
    ),
    updatedAtEpochMs = 1L,
)

private class FakeSnapshotRepository : AutomationTaskStatusRepository {
    private var overview = AutomationTaskOverview()

    override fun readOverview(): AutomationTaskOverview = overview

    override fun saveOverview(overview: AutomationTaskOverview) {
        this.overview = overview
    }

    fun encodedText(): String = overview.toString()
}

private class FakeAutomationRepository : AutomationRepository {
    override fun listRules(): List<AutomationRule> = listOf(TEST_RULE)
    override fun findRule(id: String): AutomationRule? = listRules().firstOrNull { it.id == id }
    override fun findMatchingRule(url: String, intent: String?): AutomationRule? = findRule("rule")
    override fun setRuleEnabled(id: String, enabled: Boolean) = Unit
    override fun replaceRulesFromSource(sourceUrl: String, rules: List<AutomationRule>) = Unit
    override fun addSubscription(url: String, publicKeyPem: String): Long = 0
    override fun listSubscriptions(): List<RuleSubscription> = emptyList()
    override fun markSubscriptionSynced(id: Long, epochMs: Long) = Unit
}
