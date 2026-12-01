package com.leapsea.aibrowser.domain.automation

/**
 * 在用户明确回应前，阻止自动化请求越过 Android 13 通知权限边界。
 * 该类刻意不依赖 Android，便于单元测试重复请求、拒绝和迟到回调行为。
 */
class NotificationPermissionGate {
    private var pendingAction: PendingAutomationAction? = null

    fun submit(
        action: PendingAutomationAction,
        notificationPermissionRequired: Boolean,
    ): Submission = when {
        !notificationPermissionRequired -> Submission.Execute(action)
        pendingAction != null -> Submission.AlreadyAwaitingPermission
        else -> {
            pendingAction = action
            Submission.RequestPermission
        }
    }

    fun complete(granted: Boolean): Completion {
        val action = pendingAction ?: return Completion.NoPendingAction
        pendingAction = null
        return if (granted) Completion.Execute(action) else Completion.Denied(action)
    }

    fun isAwaiting(action: PendingAutomationAction): Boolean = pendingAction == action

    fun pendingActionForTab(tabId: String): PendingAutomationAction? =
        pendingAction?.takeIf { it.tabId == tabId }

    /** 只撤销用户明确关闭的动作，不影响其他等待中的意图。 */
    fun cancel(action: PendingAutomationAction) {
        if (pendingAction == action) pendingAction = null
    }

    /** Activity 持有的待处理工作不得超过当前 Activity 实例的生命周期。 */
    fun clear() {
        pendingAction = null
    }

    sealed interface Submission {
        data class Execute(val action: PendingAutomationAction) : Submission
        data object RequestPermission : Submission
        data object AlreadyAwaitingPermission : Submission
    }

    sealed interface Completion {
        data class Execute(val action: PendingAutomationAction) : Completion
        data class Denied(val action: PendingAutomationAction) : Completion
        data object NoPendingAction : Completion
    }
}

sealed interface PendingAutomationAction {
    val tabId: String

    data class StartNodeLocAutoBrowse(
        override val tabId: String,
    ) : PendingAutomationAction

    data class StartStructuredRule(
        override val tabId: String,
        val ruleId: String,
    ) : PendingAutomationAction

    /** 权限返回前固定来源 tab/group/url，避免用户切页后把签到授权给另一个页面。 */
    data class StartNodeLocCheckIn(
        override val tabId: String,
        // group 变化会改变 WebView 数据分区，权限回调必须按原值精确拒绝迁移。
        val groupId: String,
        // URL 使用精确字符串而非 host 匹配，防止同站导航后复用旧页面授权。
        val pageUrl: String,
    ) : PendingAutomationAction
}
