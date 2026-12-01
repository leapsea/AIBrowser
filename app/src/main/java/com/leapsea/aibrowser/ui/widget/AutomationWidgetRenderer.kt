package com.leapsea.aibrowser.ui.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskOverview
import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskPhase
import com.leapsea.aibrowser.service.AutomationKeepAliveService
import com.leapsea.aibrowser.ui.browser.BrowserActivity

/** 只基于投影模型渲染兼容 API 26 的 RemoteViews，不读取网页或自动化执行器。 */
internal object AutomationWidgetRenderer {

    /**
     * 每次任务快照或组件尺寸变化时重新投影。
     * 布局选择与内容容量都来自同一个 presentation，避免指示能力和实际布局脱节。
     */
    fun render(context: Context, overview: AutomationTaskOverview, options: Bundle): RemoteViews {
        val presentation = AutomationWidgetSizePolicy.presentation(
            options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0),
            options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0),
        )
        val layout = if (presentation.expanded) {
            R.layout.widget_automation_expanded
        } else {
            R.layout.widget_automation_compact
        }
        val views = RemoteViews(context.packageName, layout)
        renderTypography(views, presentation)
        views.setOnClickPendingIntent(R.id.widget_root, returnPendingIntent(context))
        val state = AutomationWidgetProjection.project(
            overview = overview,
            nowEpochMs = System.currentTimeMillis(),
            capacity = presentation.taskCapacity,
        )
        when (state) {
            AutomationWidgetState.Empty -> renderEmpty(context, views, presentation)
            is AutomationWidgetState.Stale -> renderStale(context, views, state, presentation)
            is AutomationWidgetState.Active -> renderActive(context, views, state, presentation)
        }
        return views
    }

    /**
     * Launcher 网格的单格尺寸并不固定，因此使用已经归一化的高度尺寸桶匹配 3×2 形态。
     * 只放大中等高度布局的文字，避免小组件溢出或大组件层级失衡。
     */
    private fun renderTypography(
        views: RemoteViews,
        presentation: AutomationWidgetPresentation,
    ) {
        if (!presentation.useMediumTypography) return
        views.setTextViewTextSize(R.id.widget_title, TypedValue.COMPLEX_UNIT_SP, MEDIUM_TITLE_TEXT_SIZE_SP)
        intArrayOf(R.id.widget_status, R.id.widget_runtime, R.id.widget_remaining).forEach { viewId ->
            views.setTextViewTextSize(viewId, TypedValue.COMPLEX_UNIT_SP, MEDIUM_PRIMARY_TEXT_SIZE_SP)
        }
        intArrayOf(R.id.widget_row_one_title, R.id.widget_row_two_title).forEach { viewId ->
            views.setTextViewTextSize(viewId, TypedValue.COMPLEX_UNIT_SP, MEDIUM_TASK_TITLE_TEXT_SIZE_SP)
        }
        intArrayOf(
            R.id.widget_status_message,
            R.id.widget_row_one_phase,
            R.id.widget_row_two_phase,
            R.id.widget_other_tasks,
        ).forEach { viewId ->
            views.setTextViewTextSize(viewId, TypedValue.COMPLEX_UNIT_SP, MEDIUM_SUPPORTING_TEXT_SIZE_SP)
        }
    }

    /** 空状态停止所有动态控件，避免 Launcher 沿用上一次任务的 Chronometer。 */
    private fun renderEmpty(
        context: Context,
        views: RemoteViews,
        presentation: AutomationWidgetPresentation,
    ) {
        views.setTextViewText(R.id.widget_title, context.getString(R.string.automation_widget_empty_title))
        views.setTextViewText(R.id.widget_status, context.getString(R.string.automation_widget_empty_detail))
        views.setViewVisibility(R.id.widget_progress, View.GONE)
        views.setViewVisibility(R.id.widget_pause, View.GONE)
        views.setViewVisibility(R.id.widget_status_message, View.GONE)
        hideTimingViews(views)
        hideInactiveTaskViews(views, presentation.expanded)
        // 快捷功能不依赖后台任务，空状态仍按组件尺寸展示。
        renderQuickActions(context, views, presentation)
        views.setContentDescription(
            R.id.widget_root,
            context.getString(R.string.automation_widget_empty_description),
        )
    }

    private fun renderStale(
        context: Context,
        views: RemoteViews,
        state: AutomationWidgetState.Stale,
        presentation: AutomationWidgetPresentation,
    ) {
        // 过期快照只保留本地任务标签，不展示可能已失真的进度或计时。
        views.setTextViewText(R.id.widget_title, state.lastTaskLabel)
        views.setTextViewText(R.id.widget_status, context.getString(R.string.automation_widget_stale))
        views.setViewVisibility(R.id.widget_progress, View.GONE)
        views.setViewVisibility(R.id.widget_pause, View.GONE)
        views.setViewVisibility(R.id.widget_status_message, View.GONE)
        hideTimingViews(views)
        hideInactiveTaskViews(views, presentation.expanded)
        // 过期的是任务快照，不影响本地首页、收藏和下载入口。
        renderQuickActions(context, views, presentation)
        views.setContentDescription(
            R.id.widget_root,
            context.getString(R.string.automation_widget_stale_description, state.lastTaskLabel),
        )
    }

    private fun renderActive(
        context: Context,
        views: RemoteViews,
        state: AutomationWidgetState.Active,
        presentation: AutomationWidgetPresentation,
    ) {
        // 主任务负责紧凑布局和顶部计时；扩展行按优先级展示其余任务。
        val primary = state.tasks.first()
        views.setOnClickPendingIntent(R.id.widget_root, taskPendingIntent(context, primary.taskId))
        val indigoPrimary = context.getColor(R.color.palette_indigo_primary)
        views.setViewVisibility(R.id.widget_pause, View.VISIBLE)
        views.setOnClickPendingIntent(R.id.widget_pause, pausePendingIntent(context))
        views.setInt(R.id.widget_pause, "setColorFilter", indigoPrimary)
        renderTiming(context, views, primary, presentation)
        renderStatusMessage(views, primary, presentation)
        renderQuickActions(context, views, presentation)

        if (!presentation.expanded) {
            // 紧凑模式严格限制为单任务，剩余数量以聚合文案提示。
            views.setTextViewText(R.id.widget_title, primary.displayLabel)
            views.setTextViewText(R.id.widget_status, taskDetailText(context, primary))
            renderProgress(views, primary, R.id.widget_progress)
            views.setTextViewText(
                R.id.widget_other_tasks,
                if (state.hiddenTaskCount > 0) context.getString(R.string.automation_widget_more_compact, state.hiddenTaskCount) else "",
            )
            views.setViewVisibility(
                R.id.widget_other_tasks,
                if (state.hiddenTaskCount > 0) View.VISIBLE else View.GONE,
            )
            views.setContentDescription(
                R.id.widget_root,
                context.getString(
                    R.string.automation_widget_active_description,
                    primary.displayLabel,
                    taskDetailText(context, primary),
                ),
            )
            return
        }

        // 扩展模式的顶部区域展示总览，详细信息下沉到固定数量的任务行。
        views.setTextViewText(R.id.widget_title, context.getString(R.string.automation_widget_title))
        views.setTextViewText(
            R.id.widget_status,
            context.getString(R.string.automation_widget_active_count, state.tasks.size + state.hiddenTaskCount),
        )
        views.setViewVisibility(R.id.widget_progress, View.GONE)
        views.setContentDescription(
            R.id.widget_root,
            context.getString(
                R.string.automation_widget_active_description,
                primary.displayLabel,
                taskDetailText(context, primary),
            ),
        )

        val rowIds = intArrayOf(R.id.widget_row_one, R.id.widget_row_two, R.id.widget_row_three)
        val titleIds = intArrayOf(R.id.widget_row_one_title, R.id.widget_row_two_title, R.id.widget_row_three_title)
        val phaseIds = intArrayOf(R.id.widget_row_one_phase, R.id.widget_row_two_phase, R.id.widget_row_three_phase)
        val progressIds = intArrayOf(R.id.widget_row_one_progress, R.id.widget_row_two_progress, R.id.widget_row_three_progress)
        // 三组并行 ID 保持 RemoteViews 写入位置一一对应，避免动态 View API 依赖。
        state.tasks.forEachIndexed { index, task ->
            views.setViewVisibility(rowIds[index], View.VISIBLE)
            views.setOnClickPendingIntent(rowIds[index], taskPendingIntent(context, task.taskId))
            views.setTextViewText(titleIds[index], task.displayLabel)
            views.setTextViewText(phaseIds[index], taskDetailText(context, task))
            renderProgress(views, task, progressIds[index])
        }
        for (index in state.tasks.size until rowIds.size) views.setViewVisibility(rowIds[index], View.GONE)
        views.setTextViewText(
            R.id.widget_other_tasks,
            if (state.hiddenTaskCount > 0) context.getString(R.string.automation_widget_more_expanded, state.hiddenTaskCount) else "",
        )
        views.setViewVisibility(R.id.widget_other_tasks, if (state.hiddenTaskCount > 0) View.VISIBLE else View.GONE)
    }

    private fun renderStatusMessage(
        views: RemoteViews,
        task: AutomationWidgetTask,
        presentation: AutomationWidgetPresentation,
    ) {
        val status = task.statusMessage
        val show = presentation.showStatusMessage && !status.isNullOrBlank()
        views.setViewVisibility(R.id.widget_status_message, if (show) View.VISIBLE else View.GONE)
        if (show) {
            views.setTextViewText(R.id.widget_status_message, status)
        }
    }

    private fun renderQuickActions(
        context: Context,
        views: RemoteViews,
        presentation: AutomationWidgetPresentation,
    ) {
        if (!presentation.expanded) return
        val show = presentation.showQuickActions
        // 弹性占位只在按钮可见时参与布局，空任务时仍将功能行压在底部。
        views.setViewVisibility(R.id.widget_actions_spacer, if (show) View.VISIBLE else View.GONE)
        views.setViewVisibility(R.id.widget_actions_divider, if (show) View.VISIBLE else View.GONE)
        views.setViewVisibility(R.id.widget_actions_row, if (show) View.VISIBLE else View.GONE)
        if (show) {
            val indigoPrimary = context.getColor(R.color.palette_indigo_primary)
            views.setOnClickPendingIntent(R.id.widget_action_browser, browserHomePendingIntent(context))
            views.setInt(R.id.widget_action_browser, "setColorFilter", indigoPrimary)

            views.setOnClickPendingIntent(R.id.widget_action_search, browserSearchPendingIntent(context))
            views.setInt(R.id.widget_action_search, "setColorFilter", indigoPrimary)

            views.setOnClickPendingIntent(R.id.widget_action_bookmarks, bookmarksPendingIntent(context))
            views.setInt(R.id.widget_action_bookmarks, "setColorFilter", indigoPrimary)

            views.setOnClickPendingIntent(R.id.widget_action_downloads, downloadsPendingIntent(context))
            views.setInt(R.id.widget_action_downloads, "setColorFilter", indigoPrimary)
        }
    }

    /**
     * Chronometer 在 Launcher 进程自行刷新，应用只在任务或尺寸变化时下发基准。
     * System.nanoTime 与 elapsedRealtime 均为单调时钟，但不直接混用绝对值，只通过差值映射。
     */
    private fun renderTiming(
        context: Context,
        views: RemoteViews,
        task: AutomationWidgetTask,
        presentation: AutomationWidgetPresentation,
    ) {
        val nowNanos = System.nanoTime()
        val elapsedRealtimeMs = SystemClock.elapsedRealtime()
        val startedAtNanos = task.startedAtMonotonicNanos
        // 宽度不足或任务尚未真正启动时不占用标题行空间。
        val showRuntime = presentation.showRuntime && startedAtNanos != null
        views.setViewVisibility(R.id.widget_runtime, if (showRuntime) View.VISIBLE else View.GONE)
        if (showRuntime) {
            val elapsedMs = ((nowNanos - requireNotNull(startedAtNanos)).coerceAtLeast(0L) / NANOS_PER_MILLI)
            views.setChronometer(
                R.id.widget_runtime,
                elapsedRealtimeMs - elapsedMs,
                context.getString(R.string.automation_widget_runtime_chronometer),
                true,
            )
        } else {
            stopChronometer(views, R.id.widget_runtime)
        }

        val deadlineAtNanos = task.currentStepDeadlineAtMonotonicNanos
        // 剩余时间比累计时长更宽，只有宽组件才启用，确保状态文案仍可读。
        val showRemaining = presentation.showStepRemaining && deadlineAtNanos != null
        views.setViewVisibility(R.id.widget_remaining, if (showRemaining) View.VISIBLE else View.GONE)
        if (showRemaining) {
            val remainingMs = ((requireNotNull(deadlineAtNanos) - nowNanos).coerceAtLeast(0L) +
                NANOS_PER_MILLI - 1L) / NANOS_PER_MILLI
            views.setChronometer(
                R.id.widget_remaining,
                elapsedRealtimeMs + remainingMs,
                context.getString(R.string.automation_widget_remaining_chronometer),
                true,
            )
            views.setChronometerCountDown(R.id.widget_remaining, true)
        } else {
            stopChronometer(views, R.id.widget_remaining)
            views.setChronometerCountDown(R.id.widget_remaining, false)
        }
    }

    /** 清空动态状态时既隐藏 View，也停止 Launcher 侧的周期刷新。 */
    private fun hideTimingViews(views: RemoteViews) {
        views.setViewVisibility(R.id.widget_runtime, View.GONE)
        views.setViewVisibility(R.id.widget_remaining, View.GONE)
        stopChronometer(views, R.id.widget_runtime)
        stopChronometer(views, R.id.widget_remaining)
        views.setChronometerCountDown(R.id.widget_remaining, false)
    }

    private fun stopChronometer(views: RemoteViews, viewId: Int) {
        // RemoteViews 没有独立 stop action，running=false 即为官方停止语义。
        views.setChronometer(viewId, 0L, null, false)
    }

    private fun renderProgress(views: RemoteViews, task: AutomationWidgetTask, viewId: Int) {
        val total = task.totalUnits
        if (total == null) {
            // 未知总量不能伪装成 0%，因此直接隐藏确定型进度条。
            views.setViewVisibility(viewId, View.GONE)
        } else {
            views.setViewVisibility(viewId, View.VISIBLE)
            views.setProgressBar(viewId, total, task.completedUnits.coerceIn(0, total), false)
        }
    }

    /**
     * RemoteViews 不会在写入 Action 时验证目标 ID；紧凑布局不存在扩展行 ID，
     * 因此必须在此处按实际布局分支，不能依赖异常捕获。
     */
    private fun hideInactiveTaskViews(views: RemoteViews, expanded: Boolean) {
        if (!expanded) {
            views.setViewVisibility(R.id.widget_other_tasks, View.GONE)
            return
        }
        intArrayOf(R.id.widget_row_one, R.id.widget_row_two, R.id.widget_row_three).forEach {
            views.setViewVisibility(it, View.GONE)
        }
        views.setViewVisibility(R.id.widget_divider, View.GONE)
        views.setViewVisibility(R.id.widget_other_tasks, View.GONE)
    }

    private fun taskDetailText(context: Context, task: AutomationWidgetTask): String {
        // 签到是一次性动作，0/1 不代表进度；显示中性文案而不是“已完成 0”。
        if (task.kind == com.leapsea.aibrowser.domain.taskstatus.AutomationTaskKind.SITE_CHECK_IN) {
            return context.getString(R.string.site_check_in_progress_unknown)
        }
        val progressText = task.totalUnits?.let { total ->
            // 防御任务恢复时的短暂越界，避免生成诸如 11/10 的文案。
            context.getString(R.string.automation_widget_progress_known, task.completedUnits.coerceAtMost(total), total)
        } ?: context.getString(R.string.automation_widget_progress_unknown, task.completedUnits)
        val progressWithSkipped = if (task.skippedUnits > 0) {
            context.getString(
                R.string.automation_widget_progress_with_skipped,
                progressText,
                context.getString(R.string.automation_widget_progress_skipped, task.skippedUnits),
            )
        } else {
            progressText
        }
        return context.getString(
            R.string.automation_widget_task_detail,
            phaseText(context, task.phase),
            progressWithSkipped,
        )
    }

    private fun phaseText(context: Context, phase: AutomationTaskPhase): String = context.getString(
        // 复用 PiP 阶段词条，保证两个自动化入口的状态语义一致。
        when (phase) {
            AutomationTaskPhase.STARTING -> R.string.automation_mini_window_phase_starting
            AutomationTaskPhase.LOADING -> R.string.automation_mini_window_phase_loading
            AutomationTaskPhase.EXTRACTING -> R.string.automation_mini_window_phase_extracting
            AutomationTaskPhase.CHECKING -> R.string.automation_mini_window_phase_checking
            AutomationTaskPhase.RUNNING -> R.string.automation_mini_window_phase_running
            AutomationTaskPhase.CHECKING_IN -> R.string.automation_mini_window_phase_checking_in
            AutomationTaskPhase.WAITING -> R.string.automation_mini_window_phase_waiting
            AutomationTaskPhase.WAITING_FOR_BROWSER -> R.string.automation_mini_window_phase_waiting_browser
        }
    )

    private fun returnPendingIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        REQUEST_RETURN,
        Intent(context, BrowserActivity::class.java).apply {
            // 点击组件回到现有浏览任务，不创建重复的 Activity 实例。
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun taskPendingIntent(context: Context, taskId: String): PendingIntent = browserTaskPendingIntent(
        context,
        REQUEST_TASK_BASE + (taskId.hashCode() and REQUEST_HASH_MASK),
        BrowserActivity.ACTION_OPEN_AUTOMATION_TASK,
        taskId,
    )

    private fun browserTaskPendingIntent(
        context: Context,
        requestCode: Int,
        action: String,
        taskId: String,
    ): PendingIntent = PendingIntent.getActivity(
        context,
        requestCode,
        Intent(context, BrowserActivity::class.java).apply {
            this.action = action
            putExtra(BrowserActivity.EXTRA_AUTOMATION_TASK_ID, taskId)
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun pausePendingIntent(context: Context): PendingIntent = PendingIntent.getService(
        context,
        REQUEST_PAUSE,
        Intent(context, AutomationKeepAliveService::class.java).apply {
            // 暂停动作进入既有 Service 边界，组件本身不持有执行器引用。
            action = AutomationKeepAliveService.ACTION_PAUSE_ALL
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun browserHomePendingIntent(context: Context): PendingIntent = returnPendingIntent(context)

    private fun browserSearchPendingIntent(context: Context): PendingIntent = browserActionPendingIntent(
        context = context,
        requestCode = REQUEST_SEARCH,
        action = BrowserActivity.ACTION_WIDGET_SEARCH,
    )

    private fun bookmarksPendingIntent(context: Context): PendingIntent = browserActionPendingIntent(
        context = context,
        requestCode = REQUEST_BOOKMARKS,
        action = BrowserActivity.ACTION_WIDGET_BOOKMARKS,
    )

    // 下载与收藏共用同一主任务路由，两者不应存在任务栈差异。
    private fun downloadsPendingIntent(context: Context): PendingIntent = browserActionPendingIntent(
        context = context,
        requestCode = REQUEST_DOWNLOADS,
        action = BrowserActivity.ACTION_WIDGET_DOWNLOADS,
    )

    /**
     * 桌面组件只唤起 BrowserActivity 所在的主任务，再由主任务转发子页。
     * 直接从 Launcher 启动管理 Activity 可能命中同 affinity 的 pinned 任务，导致 PiP 内容被替换。
     */
    private fun browserActionPendingIntent(
        context: Context,
        requestCode: Int,
        action: String,
    ): PendingIntent = PendingIntent.getActivity(
        context,
        requestCode,
        Intent(context, BrowserActivity::class.java).apply {
            this.action = action
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private const val REQUEST_RETURN = 61
    private const val REQUEST_PAUSE = 62
    private const val REQUEST_SEARCH = 63
    private const val REQUEST_BOOKMARKS = 64
    private const val REQUEST_DOWNLOADS = 65
    private const val REQUEST_TASK_BASE = 1_000
    private const val REQUEST_HASH_MASK = 0x7fff
    private const val NANOS_PER_MILLI = 1_000_000L
    private const val MEDIUM_TITLE_TEXT_SIZE_SP = 16f
    private const val MEDIUM_PRIMARY_TEXT_SIZE_SP = 13f
    private const val MEDIUM_TASK_TITLE_TEXT_SIZE_SP = 14f
    private const val MEDIUM_SUPPORTING_TEXT_SIZE_SP = 12f
}
