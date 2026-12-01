package com.leapsea.aibrowser.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.appGraph
import com.leapsea.aibrowser.core.AppLogger
import com.leapsea.aibrowser.automation.AutomationSessionCoordinator
import com.leapsea.aibrowser.automation.autobrowse.AutoBrowseCoordinator
import com.leapsea.aibrowser.automation.checkin.SiteCheckInCoordinator
import com.leapsea.aibrowser.domain.automation.AutomationSession
import com.leapsea.aibrowser.domain.automation.SessionStatus
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseState
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseMessage
import com.leapsea.aibrowser.domain.checkin.SiteCheckInPhase
import com.leapsea.aibrowser.domain.checkin.SiteCheckInState
import com.leapsea.aibrowser.ui.browser.BrowserActivity
import com.leapsea.aibrowser.ui.autoBrowseMessageText
import com.leapsea.aibrowser.ui.widget.AutomationWidgetUpdater

class AutomationKeepAliveService : Service(),
    AutomationSessionCoordinator.Listener,
    AutoBrowseCoordinator.Listener,
    SiteCheckInCoordinator.Listener {
    private val coordinator by lazy { appGraph.sessionCoordinator }
    private val autoBrowseCoordinator by lazy { appGraph.autoBrowseCoordinator }
    // Service 只监听进程内 Coordinator，不从通知或 Intent 还原签到请求。
    private val siteCheckInCoordinator by lazy { appGraph.siteCheckInCoordinator }
    private val automationNetworkGuard by lazy { appGraph.automationNetworkGuard }
    private var foregroundStarted = false

    override fun onCreate() {
        super.onCreate()
        // Service 可能比签到页更晚存活；幂等启动记录器确保离页后的终态仍能落盘。
        appGraph.siteCheckInResultRecorder.start(appGraph.siteCheckInCoordinator)
        appGraph.automationTaskStatusPublisher.start()
        AutomationWidgetUpdater.ensureRegistered(this)
        automationNetworkGuard.start()
        createNotificationChannel()
        coordinator.addListener(this)
        autoBrowseCoordinator.addListener(this)
        // 先由 AppGraph 创建同一 Coordinator，避免 Service 产生第二个独立状态机。
        siteCheckInCoordinator.addListener(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE_ALL -> {
                coordinator.pauseAll("PAUSED_FROM_NOTIFICATION")
                // “暂停全部”对一次性签到是 USER_CANCELLED 终态，不保留待恢复队列。
                siteCheckInCoordinator.cancel()
                // 必须先从 boundary 移除 PENDING 签到，再让自动浏览 abandon group，否则会短暂启动已取消任务。
                autoBrowseCoordinator.stop(AutoBrowseMessage.StoppedFromNotification)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            // 所有启动 Action 只把当前进程已有任务提升为前台服务；
            // 进程重建后 Coordinator 为空，绝不能利用旧 Intent 附带的数据重建自动化。
            ACTION_START,
            ACTION_START_AUTO_BROWSE,
            ACTION_START_SITE_CHECK_IN,
            -> Unit
        }

        val sessions = coordinator.markWaitingForDetachedBrowsers()
        val autoBrowseState = autoBrowseCoordinator.currentState()
        val siteCheckInState = siteCheckInCoordinator.currentState()
        // START_STICKY 重启时新 AppGraph 为 OFF，Service 会自停而不执行签到。
        if (sessions.isEmpty() && !autoBrowseState.active && !siteCheckInState.active) {
            stopSelf()
            return START_NOT_STICKY
        }
        val promoted = runCatching {
            promoteToForeground(buildNotification(sessions, autoBrowseState, siteCheckInState))
        }.onFailure {
            // promotion 失败表示共享前台宿主不可用，所有自动化都必须停止而非只留下部分后台任务。
            AppLogger.error("FOREGROUND_PROMOTION_FAILED", it)
            // 先取消签到 boundary，避免 stop 自动浏览时等待中的签到被错误唤醒。
            // 使用 promotion 前捕获的 requestId；finish 幂等地忽略并发终态，不会误结束后续新请求。
            siteCheckInState.requestId?.let { requestId ->
                siteCheckInCoordinator.finish(requestId, com.leapsea.aibrowser.domain.checkin.SiteCheckInResult.HOST_UNAVAILABLE)
            }
            autoBrowseCoordinator.stop(AutoBrowseMessage.StoppedFromNotification)
            coordinator.pauseAll("FOREGROUND_PROMOTION_FAILED")
            stopSelf()
        }.isSuccess
        if (!promoted) return START_NOT_STICKY
        return START_STICKY
    }

    override fun onSessionsChanged(sessions: List<AutomationSession>) {
        updateNotificationIfStarted(
            sessions,
            autoBrowseCoordinator.currentState(),
            siteCheckInCoordinator.currentState(),
        )
    }

    override fun onAutoBrowseStateChanged(state: AutoBrowseState) {
        updateNotificationIfStarted(
            coordinator.activeSessions(),
            state,
            siteCheckInCoordinator.currentState(),
        )
    }

    override fun onSiteCheckInStateChanged(state: SiteCheckInState) {
        // 终态 OFF 将在没有其他任务时移除持续通知并结束 Service。
        updateNotificationIfStarted(coordinator.activeSessions(), autoBrowseCoordinator.currentState(), state)
    }

    private fun updateNotificationIfStarted(
        sessions: List<AutomationSession>,
        autoBrowseState: AutoBrowseState,
        siteCheckInState: SiteCheckInState,
    ) {
        if (sessions.isNotEmpty() || autoBrowseState.active || siteCheckInState.active) {
            // 只更新已启动的前台服务；创建请求后的 promotion 由显式 START action 触发。
            if (!foregroundStarted) return
            getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, buildNotification(sessions, autoBrowseState, siteCheckInState))
        } else if (foregroundStarted) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        coordinator.removeListener(this)
        autoBrowseCoordinator.removeListener(this)
        siteCheckInCoordinator.removeListener(this)
        // 销毁 Service 不取消任务；进程仍存活时 UI 可重新 promotion，进程死亡则自然 OFF。
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun promoteToForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        foregroundStarted = true
    }

    private fun buildNotification(
        sessions: List<AutomationSession>,
        autoBrowseState: AutoBrowseState,
        siteCheckInState: SiteCheckInState,
    ): Notification {
        val returnIntent = Intent(this, BrowserActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pauseIntent = Intent(this, AutomationKeepAliveService::class.java).apply {
            action = ACTION_PAUSE_ALL
        }
        val returnPendingIntent = PendingIntent.getActivity(
            this,
            1,
            returnIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val pausePendingIntent = PendingIntent.getService(
            this,
            2,
            pauseIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val allWaiting = sessions.isNotEmpty() &&
            sessions.all { it.status == SessionStatus.WAITING_FOR_BROWSER }
        val title = when {
            autoBrowseState.active && sessions.isNotEmpty() -> getString(
                R.string.notification_auto_and_rules_running,
                sessions.size,
            )
            autoBrowseState.active -> getString(R.string.notification_auto_browse_running)
            siteCheckInState.active -> getString(R.string.site_check_in_task_label)
            allWaiting -> getString(R.string.notification_tabs_waiting, sessions.size)
            else -> getString(R.string.notification_tabs_running, sessions.size)
        }
        val detail = when {
            autoBrowseState.active -> autoBrowseMessageText(autoBrowseState.message)
            siteCheckInState.active -> when (siteCheckInState.phase) {
                // 通知映射只反映阶段，不会因等待状态自行启动或恢复任务。
                SiteCheckInPhase.PENDING_BOUNDARY -> getString(R.string.automation_mini_window_phase_waiting)
                SiteCheckInPhase.PREPARING -> getString(R.string.automation_mini_window_phase_loading)
                SiteCheckInPhase.EXECUTING, SiteCheckInPhase.VERIFYING ->
                    getString(R.string.automation_mini_window_phase_checking_in)
                SiteCheckInPhase.OFF -> ""
            }
            else -> sessionDetail(sessions.maxByOrNull { it.updatedAtEpochMs })
        }
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_automation)
            .setContentTitle(title)
            .setContentText(detail)
            .setContentIntent(returnPendingIntent)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOnlyAlertOnce(true)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_stat_automation),
                    getString(R.string.notification_pause),
                    pausePendingIntent,
                ).build()
            )
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_stat_automation),
                    getString(R.string.notification_return),
                    returnPendingIntent,
                ).build()
            )
            .build()
    }

    private fun sessionDetail(session: AutomationSession?): String = when (session?.status) {
        SessionStatus.RUNNING -> getString(R.string.automation_session_running)
        SessionStatus.WAITING_FOR_BROWSER -> getString(R.string.automation_session_waiting_for_browser)
        SessionStatus.PAUSED -> getString(R.string.automation_session_paused)
        SessionStatus.COMPLETED -> getString(R.string.automation_session_completed)
        SessionStatus.FAILED -> getString(R.string.automation_session_failed)
        null -> ""
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notification_channel_description)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    companion object {
        const val ACTION_START = "com.leapsea.aibrowser.action.START_AUTOMATION"
        const val ACTION_START_AUTO_BROWSE = "com.leapsea.aibrowser.action.START_AUTO_BROWSE"
        const val ACTION_START_SITE_CHECK_IN = "com.leapsea.aibrowser.action.START_SITE_CHECK_IN"
        const val ACTION_PAUSE_ALL = "com.leapsea.aibrowser.action.PAUSE_ALL_AUTOMATION"
        private const val CHANNEL_ID = "automation_hosting"
        private const val NOTIFICATION_ID = 1001
    }
}
