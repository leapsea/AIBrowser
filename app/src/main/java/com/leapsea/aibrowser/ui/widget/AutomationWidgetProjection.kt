package com.leapsea.aibrowser.ui.widget

import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskOverview
import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskKind
import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskPhase

/**
 * 将稳定的脱敏任务快照裁剪为桌面组件所需的最小视图模型。
 * 该对象只额外携带 taskId 作为点击路由键，不携带 tabId、sourceId、URL 或网页内容。
 */
internal object AutomationWidgetProjection {
    const val STALE_AFTER_MILLIS = 15 * 60 * 1000L
    const val EXPANDED_TASK_CAPACITY = 3

    fun project(
        overview: AutomationTaskOverview,
        nowEpochMs: Long,
        capacity: Int,
    ): AutomationWidgetState {
        require(capacity >= 1) { "桌面组件容量必须大于 0" }
        if (overview.tasks.isEmpty()) return AutomationWidgetState.Empty

        val newestUpdate = overview.updatedAtEpochMs
        if (nowEpochMs - newestUpdate > STALE_AFTER_MILLIS) {
            return AutomationWidgetState.Stale(overview.primaryTask()?.displayLabel.orEmpty())
        }

        val tasks = overview.tasksForCapacity(capacity).map { task ->
            AutomationWidgetTask(
                taskId = task.taskId,
                displayLabel = task.displayLabel,
                // kind 是脱敏的本地展示枚举，不携带网页来源或用户数据。
                kind = task.kind,
                phase = task.phase,
                // 状态文案已由 Publisher 限长和单行化，Projection 不再解析业务语义。
                statusMessage = task.statusMessage,
                completedUnits = task.progress.completedUnits,
                totalUnits = task.progress.totalUnits?.takeIf { it > 0 },
                skippedUnits = task.progress.skippedUnits,
                startedAtMonotonicNanos = task.startedAtMonotonicNanos,
                currentStepDeadlineAtMonotonicNanos = task.currentStepDeadlineAtMonotonicNanos,
            )
        }
        return AutomationWidgetState.Active(
            tasks = tasks,
            hiddenTaskCount = (overview.activeTaskCount - tasks.size).coerceAtLeast(0),
        )
    }
}

internal sealed interface AutomationWidgetState {
    data object Empty : AutomationWidgetState
    data class Stale(val lastTaskLabel: String) : AutomationWidgetState
    data class Active(
        val tasks: List<AutomationWidgetTask>,
        val hiddenTaskCount: Int,
    ) : AutomationWidgetState
}

/** RemoteViews 尺寸策略保持纯 Kotlin，避免由不同 Launcher 的 Bundle 读取细节污染测试。 */
internal object AutomationWidgetSizePolicy {
    // 阈值按 Launcher 回传的 minWidth/minHeight 计算，避免横竖屏重排时出现信息溢出。
    private const val TIMING_MIN_WIDTH_DP = 180
    private const val REMAINING_MIN_WIDTH_DP = 250
    private const val STATUS_MSG_MIN_WIDTH_DP = 150
    private const val EXPANDED_MIN_WIDTH_DP = 180
    private const val EXPANDED_MIN_HEIGHT_DP = 140
    private const val THREE_ROWS_MIN_HEIGHT_DP = 180
    private const val ACTIONS_MIN_HEIGHT_DP = 150

    fun presentation(minWidthDp: Int, minHeightDp: Int): AutomationWidgetPresentation {
        val expanded = minWidthDp >= EXPANDED_MIN_WIDTH_DP && minHeightDp >= EXPANDED_MIN_HEIGHT_DP
        val capacity = when {
            !expanded -> 1
            minHeightDp < THREE_ROWS_MIN_HEIGHT_DP -> 2
            else -> AutomationWidgetProjection.EXPANDED_TASK_CAPACITY
        }
        return AutomationWidgetPresentation(
            expanded = expanded,
            taskCapacity = capacity,
            showRuntime = minWidthDp >= TIMING_MIN_WIDTH_DP,
            showStepRemaining = minWidthDp >= REMAINING_MIN_WIDTH_DP,
            showStatusMessage = minWidthDp >= STATUS_MSG_MIN_WIDTH_DP,
            showQuickActions = expanded && minHeightDp >= ACTIONS_MIN_HEIGHT_DP,
            useMediumTypography = expanded && minHeightDp < THREE_ROWS_MIN_HEIGHT_DP,
        )
    }

    fun taskCapacity(minWidthDp: Int, minHeightDp: Int): Int =
        presentation(minWidthDp, minHeightDp).taskCapacity
}

/** 宽度决定单行信息密度，高度决定可容纳的任务行数。 */
internal data class AutomationWidgetPresentation(
    val expanded: Boolean,
    val taskCapacity: Int,
    val showRuntime: Boolean,
    val showStepRemaining: Boolean,
    val showStatusMessage: Boolean,
    val showQuickActions: Boolean,
    /** 两行任务尺寸桶对应常见 3×2 组件，可用更高字号消化垂直空间。 */
    val useMediumTypography: Boolean,
)

internal data class AutomationWidgetTask(
    val taskId: String,
    val displayLabel: String,
    val kind: AutomationTaskKind,
    val phase: AutomationTaskPhase,
    val statusMessage: String?,
    val completedUnits: Int,
    val totalUnits: Int?,
    val skippedUnits: Int,
    /** 单调时钟仅用于本地 Chronometer 基准换算，不携带 wall clock 或页面数据。 */
    val startedAtMonotonicNanos: Long?,
    val currentStepDeadlineAtMonotonicNanos: Long?,
)
