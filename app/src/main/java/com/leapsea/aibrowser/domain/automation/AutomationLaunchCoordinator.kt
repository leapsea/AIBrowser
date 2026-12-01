package com.leapsea.aibrowser.domain.automation

/**
 * 编排自动化启动时的通知权限门、网络二次校验与动作分派。
 *
 * 协调器不依赖 Android Runtime；系统权限、具体任务启动和 UI 反馈均通过端口注入。
 * 权限返回后必须重新读取网络，不能复用提交时的可用性快照。
 */
class AutomationLaunchCoordinator(
    private val notificationPermissionRequired: () -> Boolean,
    private val networkAvailable: () -> Boolean,
    private val requestNotificationPermission: () -> Unit,
    private val startNodeLocAutoBrowse: (String) -> Unit,
    private val startStructuredRule: (String, String) -> Unit,
    private val startNodeLocCheckIn: (PendingAutomationAction.StartNodeLocCheckIn) -> Unit,
    private val onFeedback: (AutomationLaunchFeedback) -> Unit,
    private val onStateInvalidated: () -> Unit,
    private val permissionGate: NotificationPermissionGate = NotificationPermissionGate(),
) {
    /** 提交只能占用一个权限槽位，后来的请求不得覆盖先前的用户意图。 */
    fun submit(action: PendingAutomationAction) {
        when (val submission = permissionGate.submit(action, notificationPermissionRequired())) {
            is NotificationPermissionGate.Submission.Execute -> execute(submission.action)
            NotificationPermissionGate.Submission.RequestPermission -> {
                if (action is PendingAutomationAction.StartNodeLocCheckIn) {
                    onFeedback(AutomationLaunchFeedback.CheckInPermissionPending)
                }
                requestNotificationPermission()
                onStateInvalidated()
            }
            NotificationPermissionGate.Submission.AlreadyAwaitingPermission -> onStateInvalidated()
        }
    }

    /** 系统回调只能消费当前槽位一次，迟到回调只恢复真实 UI 投影。 */
    fun onNotificationPermissionResult(granted: Boolean) {
        when (val completion = permissionGate.complete(granted)) {
            is NotificationPermissionGate.Completion.Execute -> execute(completion.action)
            is NotificationPermissionGate.Completion.Denied -> {
                onFeedback(
                    AutomationLaunchFeedback.NotificationPermissionDenied(
                        checkIn = completion.action is PendingAutomationAction.StartNodeLocCheckIn,
                    ),
                )
                onStateInvalidated()
            }
            NotificationPermissionGate.Completion.NoPendingAction -> {
                onFeedback(AutomationLaunchFeedback.ClearCheckInPermissionFeedback)
                onStateInvalidated()
            }
        }
    }

    fun pendingActionForTab(tabId: String): PendingAutomationAction? = permissionGate.pendingActionForTab(tabId)

    /** 只撤销调用方指定的动作，不会误清其他 Tab 正在等待的槽位。 */
    fun cancel(action: PendingAutomationAction) {
        permissionGate.cancel(action)
    }

    /** Activity 销毁时待权限工作不能迁移到新实例或进程会话。 */
    fun clear() {
        permissionGate.clear()
    }

    private fun execute(action: PendingAutomationAction) {
        if (!networkAvailable()) {
            val checkIn = action is PendingAutomationAction.StartNodeLocCheckIn
            onFeedback(AutomationLaunchFeedback.NetworkUnavailable(checkIn))
            // 签到用长 Toast 直接替换等待反馈；普通动作延续原有的状态刷新。
            if (!checkIn) onStateInvalidated()
            return
        }
        when (action) {
            is PendingAutomationAction.StartNodeLocAutoBrowse -> startNodeLocAutoBrowse(action.tabId)
            is PendingAutomationAction.StartStructuredRule -> startStructuredRule(action.tabId, action.ruleId)
            is PendingAutomationAction.StartNodeLocCheckIn -> startNodeLocCheckIn(action)
        }
    }
}

/** UI 适配器将不同反馈频道映射为本地化短 Toast 或签到长 Toast。 */
sealed interface AutomationLaunchFeedback {
    data object CheckInPermissionPending : AutomationLaunchFeedback
    data class NotificationPermissionDenied(val checkIn: Boolean) : AutomationLaunchFeedback
    data class NetworkUnavailable(val checkIn: Boolean) : AutomationLaunchFeedback
    data object ClearCheckInPermissionFeedback : AutomationLaunchFeedback
}
