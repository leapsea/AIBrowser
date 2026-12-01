package com.leapsea.aibrowser.ui.widget

import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskKind
import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskOverview
import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskPhase
import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskProgress
import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 桌面组件的纯投影、响应式尺寸与 Android 任务路由契约。
 * RemoteViews 依赖 Launcher 进程，JVM 不直接实例化布局；
 * 因此领域投影用值断言，框架交互用局部源码和 XML 契约锁定。
 */
class AutomationWidgetProjectionTest {
    private val now = 1_000_000L

    @Test
    fun `empty overview becomes empty state`() {
        assertEquals(
            AutomationWidgetState.Empty,
            AutomationWidgetProjection.project(AutomationTaskOverview(), now, capacity = 1),
        )
    }

    @Test
    fun `compact uses only primary task and reports remaining count`() {
        val state = AutomationWidgetProjection.project(overview(taskCount = 2), now, capacity = 1)
        require(state is AutomationWidgetState.Active)
        assertEquals(listOf("Task 1"), state.tasks.map(AutomationWidgetTask::displayLabel))
        assertEquals(1, state.hiddenTaskCount)
    }

    @Test
    fun `expanded view caps at three tasks and reports all remaining tasks`() {
        val state = AutomationWidgetProjection.project(overview(taskCount = 5), now, capacity = 3)
        require(state is AutomationWidgetState.Active)
        assertEquals(listOf("Task 1", "Task 2", "Task 3"), state.tasks.map(AutomationWidgetTask::displayLabel))
        assertEquals(2, state.hiddenTaskCount)
    }

    @Test
    fun `known total is retained and unknown total does not manufacture a progress total`() {
        val overview = AutomationTaskOverview(
            tasks = listOf(task(index = 1, total = 8), task(index = 2, total = null)),
            updatedAtEpochMs = now,
        )
        val state = AutomationWidgetProjection.project(overview, now, capacity = 3)
        require(state is AutomationWidgetState.Active)
        assertEquals(8, state.tasks[0].totalUnits)
        assertEquals(null, state.tasks[1].totalUnits)
    }

    @Test
    fun `waiting phase is retained without recasting it as running`() {
        val state = AutomationWidgetProjection.project(
            overview(taskCount = 1, phase = AutomationTaskPhase.WAITING_FOR_BROWSER),
            now,
            capacity = 1,
        )
        require(state is AutomationWidgetState.Active)
        assertEquals(AutomationTaskPhase.WAITING_FOR_BROWSER, state.tasks.single().phase)
    }

    @Test
    fun `fifteen minute boundary stays fresh and later value is stale`() {
        val overview = overview(taskCount = 1, updatedAt = now - AutomationWidgetProjection.STALE_AFTER_MILLIS)
        assertTrue(AutomationWidgetProjection.project(overview, now, 1) is AutomationWidgetState.Active)
        val stale = AutomationWidgetProjection.project(overview, now + 1, 1)
        require(stale is AutomationWidgetState.Stale)
        assertEquals("Task 1", stale.lastTaskLabel)
    }

    @Test
    fun `widget task exposes only opaque task id for internal routing`() {
        val names = AutomationWidgetTask::class.java.declaredFields.map { it.name }
        assertFalse(names.any { it.contains("source", ignoreCase = true) })
        assertFalse(names.any { it.contains("url", ignoreCase = true) })
        assertEquals(listOf("taskId"), names.filter { it.contains("id", ignoreCase = true) })
    }

    @Test
    fun `size policy independently expands timing density and task rows`() {
        // 宽度只解锁单行信息密度，不应意外增加任务行。
        val minimum = AutomationWidgetSizePolicy.presentation(minWidthDp = 110, minHeightDp = 48)
        assertEquals(1, minimum.taskCapacity)
        assertFalse(minimum.expanded)
        assertFalse(minimum.showRuntime)
        assertFalse(minimum.showStepRemaining)
        assertFalse(minimum.showQuickActions)
        assertFalse(minimum.useMediumTypography)

        val wide = AutomationWidgetSizePolicy.presentation(minWidthDp = 180, minHeightDp = 48)
        assertEquals(1, wide.taskCapacity)
        assertTrue(wide.showRuntime)
        assertFalse(wide.showStepRemaining)

        val wider = AutomationWidgetSizePolicy.presentation(minWidthDp = 250, minHeightDp = 120)
        assertEquals(1, wider.taskCapacity)
        assertTrue(wider.showRuntime)
        assertTrue(wider.showStepRemaining)
        assertFalse(wider.useMediumTypography)

        // 常见 3×2 尺寸桶在容纳两条任务时提升字号，不影响上下相邻尺寸。
        val medium = AutomationWidgetSizePolicy.presentation(minWidthDp = 250, minHeightDp = 160)
        assertEquals(2, medium.taskCapacity)
        assertTrue(medium.useMediumTypography)
        assertTrue(AutomationWidgetSizePolicy.presentation(minWidthDp = 250, minHeightDp = 179).useMediumTypography)
        assertFalse(AutomationWidgetSizePolicy.presentation(minWidthDp = 250, minHeightDp = 180).useMediumTypography)

        // 高度达标后才切换扩展布局，任务容量仍受上限保护。
        val tall = AutomationWidgetSizePolicy.presentation(minWidthDp = 200, minHeightDp = 220)
        assertTrue(tall.expanded)
        assertEquals(3, tall.taskCapacity)
        assertTrue(tall.showQuickActions)
        assertFalse(tall.useMediumTypography)
        assertEquals(2, AutomationWidgetSizePolicy.taskCapacity(minWidthDp = 180, minHeightDp = 160))
    }

    @Test
    fun `medium widget typography fills three by two space without changing controls`() {
        val renderer = rendererSource().readText()
        val expanded = layoutSource("widget_automation_expanded.xml").readText()
        val typographyBlock = renderer.substringAfter("private fun renderTypography")
            .substringBefore("private fun renderEmpty")

        // 字号调整依然由 RemoteViews 渲染，不复制一套易漂移的 XML 布局。
        assertTrue(typographyBlock.contains("if (!presentation.useMediumTypography) return"))
        assertTrue(typographyBlock.contains("TypedValue.COMPLEX_UNIT_SP"))
        assertTrue(renderer.contains("MEDIUM_TITLE_TEXT_SIZE_SP = 16f"))
        assertTrue(renderer.contains("MEDIUM_PRIMARY_TEXT_SIZE_SP = 13f"))
        assertTrue(renderer.contains("MEDIUM_TASK_TITLE_TEXT_SIZE_SP = 14f"))
        assertTrue(renderer.contains("MEDIUM_SUPPORTING_TEXT_SIZE_SP = 12f"))

        // 长网页标题移到暂停按钮之后的独立整行，不再被 48dp 触控槽挤压。
        val statusMessage = expanded.indexOf("android:id=\"@+id/widget_status_message\"")
        val pauseButton = expanded.indexOf("android:id=\"@+id/widget_pause\"")
        val progress = expanded.indexOf("android:id=\"@+id/widget_progress\"")
        assertTrue(statusMessage > pauseButton)
        assertTrue(statusMessage < progress)
        assertTrue(
            expanded.substring(statusMessage, progress).contains("android:layout_width=\"match_parent\""),
        )
    }

    @Test
    fun `projection retains completed and skipped counters for local progress text formatting`() {
        val state = AutomationWidgetProjection.project(
            AutomationTaskOverview(tasks = listOf(task(index = 1, total = null)), updatedAtEpochMs = now),
            now,
            1,
        )
        require(state is AutomationWidgetState.Active)
        assertEquals(2, state.tasks.single().completedUnits)
        assertEquals(null, state.tasks.single().totalUnits)
        assertEquals(1, state.tasks.single().skippedUnits)
    }

    @Test
    fun `projection retains only monotonic timing facts needed by launcher chronometers`() {
        // 组件不保存 wall clock，避免用户调整系统时间后产生跳变。
        val state = AutomationWidgetProjection.project(
            AutomationTaskOverview(tasks = listOf(task(index = 1)), updatedAtEpochMs = now),
            now,
            1,
        )
        require(state is AutomationWidgetState.Active)

        // 起点和截止点必须保持同一单调时钟语义。
        assertEquals(10_000L, state.tasks.single().startedAtMonotonicNanos)
        assertEquals(20_000L, state.tasks.single().currentStepDeadlineAtMonotonicNanos)
    }

    @Test
    fun `site check in kind survives projection while its progress remains unknown`() {
        // Publisher 用 null total 表示不可推测进度，Projection 不能擅自把它变为 0 或 1。
        val overview = AutomationTaskOverview(
            tasks = listOf(task(index = 1, kind = AutomationTaskKind.SITE_CHECK_IN, total = null)),
            updatedAtEpochMs = now,
        )
        val state = AutomationWidgetProjection.project(overview, now, 1)
        require(state is AutomationWidgetState.Active)
        // kind 让 Renderer 区分一次性签到，避免把 0 个完成单位文本化为“已完成”。
        assertEquals(AutomationTaskKind.SITE_CHECK_IN, state.tasks.single().kind)
        // Renderer 依赖该枚举走一次性任务分支，而不应从 label 文案推断任务类型。
        assertEquals(null, state.tasks.single().totalUnits)
    }

    @Test
    fun `renderer maps the retained check in kind to an unknown progress label`() {
        // RemoteViews 本身难以在 JVM 中构造，因此锁定 Renderer 的局部映射契约。
        val renderer = rendererSource().readText()
        val detailBlock = renderer.substringAfter("private fun taskDetailText")
            .substringBefore("private fun phaseText")
        // Renderer 必须在通用计数文案之前处理签到，否则未知总量会显示不准确的完成数。
        assertTrue(detailBlock.contains("AutomationTaskKind.SITE_CHECK_IN"))
        assertTrue(detailBlock.contains("site_check_in_progress_unknown"))
    }

    @Test
    fun `renderer delegates running clocks to launcher and both layouts expose timing slots`() {
        // Chronometer 由 Launcher 逐秒刷新，应用不启动组件轮询。
        val renderer = rendererSource().readText()
        val compact = layoutSource("widget_automation_compact.xml").readText()
        val expanded = layoutSource("widget_automation_expanded.xml").readText()

        assertTrue(renderer.contains("views.setChronometer("))
        assertTrue(renderer.contains("views.setChronometerCountDown(R.id.widget_remaining, true)"))
        assertTrue(renderer.contains("SystemClock.elapsedRealtime()"))
        // 两套布局 ID 保持一致，Renderer 才能在尺寸切换时安全重用。
        listOf(compact, expanded).forEach { layout ->
            assertTrue(layout.contains("android:id=\"@+id/widget_runtime\""))
            assertTrue(layout.contains("android:id=\"@+id/widget_remaining\""))
            assertTrue(layout.contains("<Chronometer"))
        }
    }

    @Test
    fun `widget child destinations route through browser task instead of replacing pip content`() {
        val renderer = rendererSource().readText()
        val browser = browserSource().readText()
        val navigationBlock = browser.substringAfter("private fun handleBrowserViewIntent")
            .substringBefore("override fun onRestart")

        // Launcher 不得直接启动同 taskAffinity 的子 Activity，否则可能将它压入 pinned 任务。
        assertFalse(renderer.contains("Intent(context, DownloadManagementActivity::class.java)"))
        assertFalse(renderer.contains("Intent(context, BookmarkManagementActivity::class.java)"))
        assertTrue(renderer.contains("Intent(context, BrowserActivity::class.java)"))
        assertTrue(renderer.contains("BrowserActivity.ACTION_WIDGET_DOWNLOADS"))
        assertTrue(renderer.contains("BrowserActivity.ACTION_WIDGET_BOOKMARKS"))

        // BrowserActivity 先消费唯一 action，再从主任务内打开对应管理页。
        assertTrue(navigationBlock.contains("ACTION_WIDGET_DOWNLOADS"))
        assertTrue(navigationBlock.contains("Intent(this, DownloadManagementActivity::class.java)"))
        assertTrue(navigationBlock.contains("ACTION_WIDGET_BOOKMARKS"))
        assertTrue(navigationBlock.contains("Intent(this, BookmarkManagementActivity::class.java)"))
        assertTrue(navigationBlock.contains("source.action = null"))
    }

    @Test
    fun `empty and stale states retain size eligible quick actions`() {
        val renderer = rendererSource().readText()
        val expandedLayout = layoutSource("widget_automation_expanded.xml").readText()
        val emptyBlock = renderer.substringAfter("private fun renderEmpty")
            .substringBefore("private fun renderStale")
        val staleBlock = renderer.substringAfter("private fun renderStale")
            .substringBefore("private fun renderActive")

        // 暂停只有任务时可用，底部功能则只受 presentation 尺寸策略控制。
        listOf(emptyBlock, staleBlock).forEach { block ->
            assertTrue(block.contains("views.setViewVisibility(R.id.widget_pause, View.GONE)"))
            assertTrue(block.contains("renderQuickActions(context, views, presentation)"))
            assertFalse(block.contains("R.id.widget_actions_row, View.GONE"))
        }
        // 任务行收起后由权重占位消化剩余高度，功能行保持在组件底部。
        assertTrue(expandedLayout.contains("android:id=\"@+id/widget_actions_spacer\""))
        assertTrue(expandedLayout.contains("android:layout_height=\"0dp\""))
        assertTrue(expandedLayout.contains("android:layout_weight=\"1\""))
        assertTrue(renderer.contains("R.id.widget_actions_spacer, if (show) View.VISIBLE else View.GONE"))
    }

    private fun overview(
        taskCount: Int,
        phase: AutomationTaskPhase = AutomationTaskPhase.RUNNING,
        updatedAt: Long = now,
    ): AutomationTaskOverview = AutomationTaskOverview(
        // 顺序列表用于同时检查主任务选择和容量截断。
        tasks = (1..taskCount).map { task(it, phase = phase) },
        updatedAtEpochMs = updatedAt,
    )

    private fun task(
        index: Int,
        phase: AutomationTaskPhase = AutomationTaskPhase.RUNNING,
        total: Int? = 10,
        kind: AutomationTaskKind = AutomationTaskKind.AUTO_BROWSE,
    ): AutomationTaskSnapshot = AutomationTaskSnapshot(
        // 测试标识只留在输入快照，WidgetTask 的隐私断言会检查它们未泄漏。
        taskId = "task-$index",
        tabId = "tab-$index",
        kind = kind,
        phase = phase,
        sourceId = "source-$index",
        displayLabel = "Task $index",
        progress = AutomationTaskProgress(completedUnits = 2, totalUnits = total, skippedUnits = 1),
        updatedAtEpochMs = now,
        startedAtMonotonicNanos = 10_000L.takeIf { kind == AutomationTaskKind.AUTO_BROWSE },
        currentStepDeadlineAtMonotonicNanos = 20_000L.takeIf { kind == AutomationTaskKind.AUTO_BROWSE },
    )

    private fun rendererSource(): File = listOf(
        // Gradle 可从 app/ 或模块目录运行；两条路径使静态契约在两种入口都可复现。
        File("src/main/java/com/leapsea/aibrowser/ui/widget/AutomationWidgetRenderer.kt"),
        File("app/src/main/java/com/leapsea/aibrowser/ui/widget/AutomationWidgetRenderer.kt"),
    ).firstOrNull(File::isFile) ?: error("找不到 AutomationWidgetRenderer.kt")

    // BrowserActivity 是桌面快捷动作的主任务边界，与 Renderer 必须成对验证。
    private fun browserSource(): File = listOf(
        File("src/main/java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt"),
        File("app/src/main/java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt"),
    ).firstOrNull(File::isFile) ?: error("找不到 BrowserActivity.kt")

    private fun layoutSource(name: String): File = listOf(
        File("src/main/res/layout/$name"),
        File("app/src/main/res/layout/$name"),
    ).firstOrNull(File::isFile) ?: error("找不到 $name")
}
