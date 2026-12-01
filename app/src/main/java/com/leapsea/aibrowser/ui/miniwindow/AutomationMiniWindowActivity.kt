package com.leapsea.aibrowser.ui.miniwindow

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.view.View
import android.view.WindowManager
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.appGraph
import com.leapsea.aibrowser.automation.taskstatus.AutomationTaskStatusPublisher
import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskKind
import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskOverview
import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskPhase
import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskSnapshot
import com.leapsea.aibrowser.domain.miniwindow.MiniWindowSettings
import com.leapsea.aibrowser.domain.miniwindow.MiniWindowSettingsRepository
import com.leapsea.aibrowser.domain.miniwindow.PictureInPictureKeepScreenOnPolicy
import com.leapsea.aibrowser.service.AutomationKeepAliveService
import com.leapsea.aibrowser.ui.browser.BrowserActivity
import com.leapsea.aibrowser.ui.theme.ThemedActivity

/**
 * 独立状态型 PiP。它不持有或缩放 WebView，只消费与未来 App Widget 相同的任务快照 API。
 */
class AutomationMiniWindowActivity : ThemedActivity(), AutomationTaskStatusPublisher.Listener {
    private lateinit var root: View
    private lateinit var title: TextView
    private lateinit var phase: TextView
    /**
     * 时长复用阶段行的剩余宽度，初始隐藏以保证非自动浏览任务不会增加 PiP 内容高度。
     * 每秒更新其文本和自然语言描述，但不设置 live region 或触发主动播报。
     */
    private lateinit var runtime: TextView
    private lateinit var progress: ProgressBar
    private lateinit var detail: TextView
    /**
     * 自动浏览的累计值与通用详情分离，保证每次渲染都能按任务种类重置上一种展示状态。
     * 计数容器只负责可用宽度的分配，不承载任务进度的领域语义。
     */
    private lateinit var autoCounts: View
    private lateinit var completedCount: TextView
    private lateinit var skippedCount: TextView
    private lateinit var otherTasks: TextView

    private var requestedPictureInPicture = false
    private var returningToBrowser = false
    private var started = false
    private var keepScreenOnInPictureInPicture = false
    /**
     * 起点来自任务快照而非 wall clock，Activity 重入 PiP 后仍可对同一进程会话重算完整时长。
     * Handler 只在 onStart..onStop 内存活，不能把每秒 UI 刷新泄漏为后台任务或 Publisher 广播。
     */
    private var runtimeStartedAtNanos: Long? = null
    private var renderedPhase = AutomationTaskPhase.STARTING
    private var currentStepDeadlineAtNanos: Long? = null
    private var currentTaskId: String? = null
    private val runtimeHandler = Handler(Looper.getMainLooper())
    private val runtimeTicker = object : Runnable {
        override fun run() {
            renderPhaseTick()
            renderRuntimeTick()
            scheduleRuntimeTicker()
        }
    }
    private val miniWindowSettingsListener = MiniWindowSettingsRepository.Listener { settings ->
        runOnUiThread {
            keepScreenOnInPictureInPicture = settings.keepScreenOnInPictureInPicture
            reconcileKeepScreenOnFlag()
        }
    }

    /**
     * 打开 PiP 时完成布局和状态注入。
     * 没有任何可展示任务时直接关闭，避免空窗口误导用户。
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_automation_mini_window)
        root = findViewById(R.id.automation_mini_window_root)
        title = findViewById(R.id.automation_mini_window_title)
        phase = findViewById(R.id.automation_mini_window_phase)
        runtime = findViewById(R.id.automation_mini_window_runtime)
        progress = findViewById(R.id.automation_mini_window_progress)
        detail = findViewById(R.id.automation_mini_window_detail)
        autoCounts = findViewById(R.id.automation_mini_window_auto_counts)
        completedCount = findViewById(R.id.automation_mini_window_completed_count)
        skippedCount = findViewById(R.id.automation_mini_window_skipped_count)
        otherTasks = findViewById(R.id.automation_mini_window_other_tasks)
        configureBackNavigation()

        appGraph.automationTaskStatusPublisher.start()
        val overview = appGraph.automationTaskStatusPublisher.currentOverview()
        if (overview.tasks.isEmpty()) {
            Toast.makeText(this, R.string.automation_mini_window_no_active_task, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        render(overview)
        root.post(::enterMiniWindow)
    }

    /**
     * 生命周期前台恢复后进入监听状态，并按配置恢复运行状态。
     */
    override fun onStart() {
        super.onStart()
        started = true
        appGraph.automationTaskStatusPublisher.addListener(this)
        appGraph.miniWindowSettingsRepository.addListener(miniWindowSettingsListener)
        keepScreenOnInPictureInPicture = appGraph.miniWindowSettingsRepository.load()
            .keepScreenOnInPictureInPicture
        reconcileKeepScreenOnFlag()
        scheduleRuntimeTicker()
    }

    /**
     * 离屏时清理监听和运行时定时器，阻断后台循环。
     */
    override fun onStop() {
        started = false
        runtimeHandler.removeCallbacks(runtimeTicker)
        clearKeepScreenOnFlag()
        appGraph.miniWindowSettingsRepository.removeListener(miniWindowSettingsListener)
        appGraph.automationTaskStatusPublisher.removeListener(this)
        super.onStop()
    }

    /**
     * 销毁时执行最终清理，确保 keep-screen flag 与回调都被移除。
     */
    override fun onDestroy() {
        runtimeHandler.removeCallbacks(runtimeTicker)
        clearKeepScreenOnFlag()
        super.onDestroy()
    }

    /**
     * 新 Intent 到达时按当前快照重绘显示，保证同一实例可恢复到最新任务。
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        appGraph.automationTaskStatusPublisher.currentOverview().takeIf { it.tasks.isNotEmpty() }
            ?.let(::render)
        if (!isInPictureInPictureMode) root.post(::enterMiniWindow)
    }

    /**
     * 外部任务变更的主入口，空列表直接退出，非空即重绘主任务。
     */
    override fun onTaskOverviewChanged(overview: AutomationTaskOverview) {
        runOnUiThread {
            if (overview.tasks.isEmpty()) {
                finish()
            } else {
                render(overview)
            }
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        reconcileKeepScreenOnFlag()
        if (!isInPictureInPictureMode && requestedPictureInPicture && !returningToBrowser) {
            returnToBrowser()
        }
    }

    /**
     * 统一从硬件返回动作回到浏览器主页，避免 PiP 中止后留在空壳状态。
     */
    @SuppressLint("GestureBackNavigation", "MissingSuperCall")
    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onBackPressed() {
        returnToBrowser()
    }

    /**
     * Android 13+ 注册系统返回监听，保持系统返回与传统按键一致。
     */
    private fun configureBackNavigation() {
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                ::returnToBrowser,
            )
        }
    }

    /**
     * 进入 PiP 前做一次支持能力与任务状态校验。
     */
    private fun enterMiniWindow() {
        if (isFinishing || isDestroyed || isInPictureInPictureMode) return
        if (!isSupported(this)) {
            Toast.makeText(this, R.string.automation_mini_window_unavailable, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val entered = runCatching { enterPictureInPictureMode(createPictureInPictureParams()) }
            .getOrDefault(false)
        requestedPictureInPicture = entered
        if (!entered) {
            Toast.makeText(this, R.string.automation_mini_window_enter_failed, Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    /**
     * 将总览映射为屏显模型：标题、阶段、计时、进度和额外任务计数。
     */
    private fun render(overview: AutomationTaskOverview) {
        val task = overview.primaryTask() ?: return
        currentTaskId = task.taskId
        title.text = when (task.kind) {
            AutomationTaskKind.AUTO_BROWSE -> getString(R.string.automation_node_loc_rule_name)
            AutomationTaskKind.SITE_CHECK_IN -> getString(R.string.site_check_in_task_label)
            AutomationTaskKind.STRUCTURED_RULE -> task.displayLabel
        }
        renderedPhase = task.phase
        currentStepDeadlineAtNanos = task.currentStepDeadlineAtMonotonicNanos.takeIf {
            task.kind == AutomationTaskKind.AUTO_BROWSE && task.phase == AutomationTaskPhase.RUNNING
        }
        renderPhaseTick()
        renderRuntime(task)
        renderProgress(task)
        otherTasks.visibility = if (overview.activeTaskCount > 1) View.VISIBLE else View.GONE
        otherTasks.text = getString(
            R.string.automation_mini_window_other_tasks,
            overview.activeTaskCount - 1,
        )
        if (requestedPictureInPicture || isInPictureInPictureMode) {
            setPictureInPictureParams(createPictureInPictureParams())
        }
    }

    /**
     * 时长仅由 AUTO_BROWSE 的单调会话起点驱动；任务切换时必须清空，避免无障碍服务读取旧会话。
     * ticker 不触发 Publisher，因此每秒更新只局限在 PiP 的可见生命周期。
     */
    private fun renderRuntime(task: AutomationTaskSnapshot) {
        runtimeStartedAtNanos = task.startedAtMonotonicNanos.takeIf {
            task.kind == AutomationTaskKind.AUTO_BROWSE
        }
        if (runtimeStartedAtNanos == null) {
            runtime.text = ""
            runtime.contentDescription = ""
            runtime.visibility = View.GONE
            scheduleRuntimeTicker()
            return
        }
        runtime.visibility = View.VISIBLE
        renderRuntimeTick()
        scheduleRuntimeTicker()
    }

    /**
     * PiP 只投影引擎发布的截止点，不在展示层创建或推进任务计时。
     * 非阅读阶段立即回退到通用阶段文案，避免页面切换后残留上一帖秒数。
     */
    private fun renderPhaseTick() {
        val deadlineAtNanos = currentStepDeadlineAtNanos
        if (deadlineAtNanos != null && renderedPhase == AutomationTaskPhase.RUNNING) {
            val remainingSeconds = AutomationRuntimeFormatter.remainingSeconds(
                deadlineAtNanos,
                System.nanoTime(),
            )
            // 固定数字 Span 同时约束测量与绘制，不再依赖设备字体是否真等宽。
            // TalkBack 仍使用普通数字的自然语句，不读取视觉槽位。
            phase.text = StableNumericTextFactory.createCountdown(
                context = this,
                templateResId = R.string.automation_mini_window_phase_running_countdown_display,
                remainingSeconds = remainingSeconds,
            )
            phase.contentDescription = getString(
                R.string.automation_mini_window_phase_running_countdown,
                remainingSeconds,
            )
        } else {
            phase.text = renderedPhase.localizedText()
            phase.contentDescription = phase.text
        }
    }

    /**
     * 基于系统纳秒单调时钟与当前阶段起点计算可读时长。
     */
    private fun renderRuntimeTick() {
        val startedAtNanos = runtimeStartedAtNanos ?: return
        val parts = AutomationRuntimeFormatter.elapsedParts(startedAtNanos, System.nanoTime())
        runtime.text = StableNumericTextFactory.createClock(
            context = this,
            templateResId = R.string.automation_mini_window_runtime,
            formattedClock = AutomationRuntimeFormatter.formatElapsedSeconds(parts.totalSeconds),
        )
        runtime.contentDescription = if (parts.hours > 0) {
            getString(
                R.string.automation_mini_window_runtime_accessibility_hours,
                parts.hours,
                parts.minutes,
                parts.seconds,
            )
        } else {
            getString(
                R.string.automation_mini_window_runtime_accessibility_minutes,
                parts.minutes,
                parts.seconds,
            )
        }
    }

    private fun scheduleRuntimeTicker() {
        runtimeHandler.removeCallbacks(runtimeTicker)
        if (started && (runtimeStartedAtNanos != null || currentStepDeadlineAtNanos != null)) {
            // 仅在可见生命周期排队，后台或已切换任务时不保留每秒回调。
            runtimeHandler.postDelayed(runtimeTicker, RUNTIME_TICK_INTERVAL_MS)
        }
    }

    private fun renderProgress(task: AutomationTaskSnapshot) {
        val taskProgress = task.progress
        val total = taskProgress.totalUnits
        progress.visibility = if (total != null && total > 0) View.VISIBLE else View.GONE
        if (total != null && total > 0) {
            progress.max = total
            progress.progress = taskProgress.completedUnits.coerceIn(0, total)
        }
        // 两种底部内容互斥，避免任务类型切换后保留上一类的文字或挤占计数可用宽度。
        val isAutoBrowse = task.kind == AutomationTaskKind.AUTO_BROWSE
        detail.visibility = if (task.statusMessage != null) View.VISIBLE else View.GONE
        detail.text = task.statusMessage ?: ""
        
        autoCounts.visibility = if (isAutoBrowse) View.VISIBLE else View.GONE
        if (isAutoBrowse) {
            // 两个独立文本控件由同一剩余宽度平分，累加的大数只会在各自半区内省略。
            completedCount.text = getString(
                R.string.automation_mini_window_completed_count,
                taskProgress.completedUnits,
            )
            skippedCount.text = getString(
                R.string.automation_mini_window_skipped_count,
                taskProgress.skippedUnits,
            )
        } else {
            // 非自动浏览任务不消费计数槽，清空文本以避免辅助服务缓存过期数值。
            completedCount.text = ""
            skippedCount.text = ""
            if (task.statusMessage == null) {
                detail.visibility = View.VISIBLE
                detail.text = when (task.kind) {
                    AutomationTaskKind.STRUCTURED_RULE -> if (total == null) {
                        getString(
                            R.string.automation_mini_window_rule_progress_unknown,
                            taskProgress.completedUnits,
                        )
                    } else {
                        getString(
                            R.string.automation_mini_window_rule_progress,
                            taskProgress.completedUnits.coerceAtMost(total),
                            total,
                        )
                    }
                    // 一次性签到没有可推断百分比；终态会从任务投影中移除。
                    AutomationTaskKind.SITE_CHECK_IN -> getString(R.string.site_check_in_progress_unknown)
                    AutomationTaskKind.AUTO_BROWSE -> ""
                }
            }
        }
    }

    private fun AutomationTaskPhase.localizedText(): String = getString(
        when (this) {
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

    /** 集中构造参数，使入口、动态更新和设备测试使用完全相同的动作契约。 */
    internal fun createPictureInPictureParams(): PictureInPictureParams {
        val pauseIntent = Intent(this, AutomationKeepAliveService::class.java).apply {
            action = AutomationKeepAliveService.ACTION_PAUSE_ALL
        }
        val returnIntent = Intent(this, BrowserActivity::class.java).apply {
            action = BrowserActivity.ACTION_OPEN_AUTOMATION_TASK
            currentTaskId?.let { putExtra(BrowserActivity.EXTRA_AUTOMATION_TASK_ID, it) }
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pauseAction = RemoteAction(
            Icon.createWithResource(this, R.drawable.ic_pause),
            getString(R.string.notification_pause),
            getString(R.string.automation_mini_window_pause_description),
            PendingIntent.getService(
                this,
                REQUEST_PAUSE,
                pauseIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        val returnAction = RemoteAction(
            Icon.createWithResource(this, R.drawable.ic_home),
            getString(R.string.notification_return),
            getString(R.string.automation_mini_window_return_description),
            PendingIntent.getActivity(
                this,
                REQUEST_RETURN,
                returnIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(PIP_ASPECT_WIDTH, PIP_ASPECT_HEIGHT))
            .setActions(listOf(pauseAction, returnAction))
        val sourceRect = Rect()
        if (root.getGlobalVisibleRect(sourceRect)) builder.setSourceRectHint(sourceRect)
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setAutoEnterEnabled(false)
            builder.setSeamlessResizeEnabled(false)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            builder.setTitle(title.text)
            builder.setSubtitle(phase.contentDescription ?: phase.text)
        }
        return builder.build()
    }

    private fun returnToBrowser() {
        if (returningToBrowser) return
        returningToBrowser = true
        startActivity(
            Intent(this, BrowserActivity::class.java).apply {
                action = BrowserActivity.ACTION_OPEN_AUTOMATION_TASK
                currentTaskId?.let { putExtra(BrowserActivity.EXTRA_AUTOMATION_TASK_ID, it) }
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
        )
        finish()
    }

    /** Window 标志只由三个状态共同决定；任何一个条件失效都立即释放。 */
    private fun reconcileKeepScreenOnFlag() {
        if (
            PictureInPictureKeepScreenOnPolicy.shouldKeepScreenOn(
                enabled = keepScreenOnInPictureInPicture,
                inPictureInPicture = isInPictureInPictureMode,
                started = started,
            )
        ) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            clearKeepScreenOnFlag()
        }
    }

    private fun clearKeepScreenOnFlag() {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    companion object {
        private const val REQUEST_PAUSE = 41
        private const val REQUEST_RETURN = 42
        private const val RUNTIME_TICK_INTERVAL_MS = 1_000L
        // 2:1 在 OEM 的 PiP 比例范围内压缩无效上下空间，同时仍保留三行状态与固定暂停动作槽。
        private const val PIP_ASPECT_WIDTH = 2
        private const val PIP_ASPECT_HEIGHT = 1

        fun createIntent(context: Context): Intent =
            Intent(context, AutomationMiniWindowActivity::class.java)

        fun isSupported(context: Context): Boolean =
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }
}
