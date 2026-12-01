package com.leapsea.aibrowser.ui.checkin

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SiteCheckInBrowserContractTest {
    // Switch 隔离和来源变更撤销依赖同一 Activity 代码路径，源码契约避免它们被无关状态重构绕过。
    @Test
    fun `page automation switch excludes check in and own pending stays enabled`() {
        val source = automationSource()
        val projector = menuProjectorSource()
        // 函数切片使后续相同字符串出现在其他菜单代码中时不会掩盖状态串扰。
        val refresh = function(source, "fun refreshAutomationUi(", "private fun updateFloatingBallBackground")
        val render = function(source, "private fun renderCheckInMenuState(", "private fun checkInMenuMessageRes")

        // 页面规则只使用 pageAutomationActive；签到只加入浮球聚合，不能串入规则 Switch checked。
        assertTrue(projector.contains("val pageAutomationActive = ruleActive || autoBrowseActive"))
        assertTrue(projector.contains("floatingBallActive = pageAutomationActive || checkInActive"))
        assertTrue(projector.contains("checked = overview.pageAutomationActive || awaitingNotificationPermission"))
        assertTrue(refresh.contains("automationRuleSwitch.isChecked = projection.checked"))
        assertTrue(refresh.contains("updateFloatingBallBackground(menuOverview.floatingBallActive)"))
        // 同 Tab pending 必须维持用户可关闭的开关，只有其他 Tab 活跃任务会禁用。
        assertTrue(render.contains("automationCheckInSwitch.isEnabled = !busyElsewhere"))
        assertTrue(!render.contains("&& pending == null"))
    }

    @Test
    fun `check in feedback keeps its network channel and hydrates eligible pages once`() {
        val source = automationSource()
        val launch = launchSource()
        val feedback = function(source, "private fun handleAutomationLaunchFeedback(", "fun handleNotificationPermissionResult")
        val render = function(source, "private fun renderCheckInMenuState(", "private fun checkInMenuMessageRes")
        val listener = function(source, "private val siteCheckInStateListener", "fun cancelCheckInForSourceChange")
        // 签到投影门与监听器的生命周期由控制器 destroy() 收口，Activity onDestroy 只调用它。
        val destroy = function(source, "fun destroy()", "private val siteCheckInStateListener")
        assertTrue(function(browserSource(), "override fun onDestroy()", "private fun toast(message: String)").contains("automation.destroy()"))

        // 协调器在权限返回后重验网络，并用 checkIn 标记保持两种反馈频道。
        assertTrue(launch.contains("if (!networkAvailable())"))
        assertTrue(launch.contains("val checkIn = action is PendingAutomationAction.StartNodeLocCheckIn"))
        assertTrue(launch.contains("AutomationLaunchFeedback.NetworkUnavailable(checkIn)"))
        assertTrue(launch.contains("if (!checkIn) onStateInvalidated()"))
        val networkFeedback = branch(
            feedback,
            "is AutomationLaunchFeedback.NetworkUnavailable ->",
            "AutomationLaunchFeedback.ClearCheckInPermissionFeedback",
        )
        assertTrue(networkFeedback.contains("showCheckInLongToast(getString(R.string.automation_check_in_network_unavailable))"))
        assertTrue(networkFeedback.contains("toast(getString(R.string.automation_network_unavailable))"))

        // 排队的 listener 必须先过生命周期门，再产生 Toast 或刷新已销毁 Activity 的 View。
        val lifecycleGuard = listener.indexOf("if (!checkInUiAlive) return@runOnUiThread")
        val stateToast = listener.indexOf("checkInToastEvents.shouldShowState(state)")
        val stateRefresh = listener.indexOf("refreshAutomationUi(coordinator.activeSessions(), autoBrowseCoordinator.currentState())")
        assertTrue(lifecycleGuard >= 0 && lifecycleGuard < stateToast && stateToast < stateRefresh)

        // 首个 eligible 渲染必须完成 hydration，即使当时没有其他 Tab 的活跃签到。
        val hydration = render.indexOf("val firstEligibleHydration = !checkInBusyHydrated")
        val markHydrated = render.indexOf("checkInBusyHydrated = true")
        val firstBranch = render.indexOf("if (firstEligibleHydration)")
        val laterBranch = render.indexOf("} else if (checkInToastEvents.shouldShowBusy")
        assertTrue(hydration >= 0 && markHydrated > hydration && firstBranch > markHydrated)
        // 历史任务只进入 prime 分支；之后状态才走 shouldShowBusy 去重并允许反馈。
        assertTrue(render.indexOf("checkInToastEvents.primeBusy", firstBranch) in (firstBranch + 1) until laterBranch)
        assertTrue(laterBranch > firstBranch && render.indexOf("checkInToastEvents.shouldShowBusy", laterBranch) > laterBranch)
        // 全源码禁止旧状态控件 ID，避免布局删掉后 Activity 残留 findViewById 或可见性写入。
        assertTrue(!source.contains("automation_menu_check_in_status"))
        assertTrue(!browserSource().contains("automation_menu_check_in_status"))
        val longToast = function(source, "private fun showCheckInLongToast", "private fun checkInMenuMessageRes")
        assertTrue(longToast.contains("Toast.LENGTH_LONG"))
        assertTrue(longToast.indexOf("checkInToast?.cancel()") < longToast.indexOf("Toast.makeText"))
        val contentDescription = function(render, "automationCheckInSwitch.contentDescription", "\n    }")
        // Switch 仅暴露本地化标题；阶段/结果由 Toast 反馈，不能把动态文本塞入 TalkBack 描述。
        assertTrue(contentDescription.contains("getString(R.string.automation_check_in_switch)"))
        assertTrue(!contentDescription.contains("checkInMenuMessageRes") && !contentDescription.contains("checkInResultMessageRes"))
        // 销毁门应先关闭，再允许排队回调失效并移除 coordinator listener。
        assertTrue(destroy.indexOf("checkInUiAlive = false") < destroy.indexOf("removeListener(siteCheckInStateListener)"))
    }

    @Test
    fun `permission completion replaces stale check in toast without status view`() {
        val source = automationSource()
        val permission = function(source, "fun handleNotificationPermissionResult", "fun refreshAutomationUi(")
        val feedback = function(source, "private fun handleAutomationLaunchFeedback(", "fun handleNotificationPermissionResult")
        val denied = branch(
            feedback,
            "is AutomationLaunchFeedback.NotificationPermissionDenied ->",
            "is AutomationLaunchFeedback.NetworkUnavailable ->",
        )

        // Activity 只适配本地化反馈；权限槽位消费和迟到回调由领域协调器保证。
        assertTrue(permission.contains("automationLaunchCoordinator.onNotificationPermissionResult(granted)"))
        assertTrue(denied.contains("if (feedback.checkIn) showCheckInLongToast(message) else toast(message)"))
        assertTrue(feedback.contains("AutomationLaunchFeedback.ClearCheckInPermissionFeedback -> checkInToast?.cancel()"))
        val launch = launchSource()
        assertTrue(launch.contains("NotificationPermissionGate.Completion.NoPendingAction ->"))
        assertTrue(launch.contains("onFeedback(AutomationLaunchFeedback.ClearCheckInPermissionFeedback)"))
        assertTrue(launch.contains("onStateInvalidated()"))
    }

    @Test
    fun `source change callbacks cancel pending work and refresh late permission result`() {
        // WebViewClient 已从 BrowserActivity 拆入 BrowserWebViewFactory。
        val source = webViewFactorySource()
        // WebClient 范围内验证两个回调，避免只检测任一回调导致 SPA 路径漏撤销。
        val webClient = function(source, "webViewClient = object : WebViewClient()", "setDownloadListener")
        // 撤销与权限回调位于 AutomationUiController；WebView 回调由 BrowserWebViewFactory 调用它。
        val automation = automationSource()
        val cancel = function(automation, "fun cancelCheckInForSourceChange", "private fun createAutomationLaunchCoordinator")
        val permission = function(automation, "fun handleNotificationPermissionResult", "fun refreshAutomationUi(")
        val pageStarted = function(webClient, "override fun onPageStarted", "override fun doUpdateVisitedHistory")
        val history = function(webClient, "override fun doUpdateVisitedHistory", "override fun shouldInterceptRequest")

        // 两个导航回调都必须调用集中函数，确保普通导航与 SPA history 行为一致。
        assertTrue(pageStarted.contains("cancelCheckInForSourceChange(tabId, url)"))
        assertTrue(history.contains("cancelCheckInForSourceChange(tabId, url)"))
        assertTrue(cancel.contains("automationLaunchCoordinator.pendingActionForTab(tabId) as? PendingAutomationAction.StartNodeLocCheckIn"))
        assertTrue(cancel.contains("automationLaunchCoordinator.cancel(pending)"))
        assertTrue(cancel.contains("refreshAutomationUi(coordinator.activeSessions(), autoBrowseCoordinator.currentState())"))
        // 权限系统迟到回调仍必须进入协调器，由 NoPending 分支撤销反馈并刷新。
        assertTrue(permission.contains("automationLaunchCoordinator.onNotificationPermissionResult(granted)"))
        val launch = launchSource()
        assertTrue(launch.contains("AutomationLaunchFeedback.ClearCheckInPermissionFeedback"))
        assertTrue(launch.contains("onStateInvalidated()"))
    }

    private fun browserSource(): String = sourceFile("java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt").readText()

    private fun webViewFactorySource(): String =
        sourceFile("java/com/leapsea/aibrowser/ui/browser/BrowserWebViewFactory.kt").readText()

    // 签到面板、启动反馈与来源撤销已从 BrowserActivity 拆入 AutomationUiController。
    private fun automationSource(): String =
        sourceFile("java/com/leapsea/aibrowser/ui/browser/AutomationUiController.kt").readText()

    private fun launchSource(): String =
        sourceFile("java/com/leapsea/aibrowser/domain/automation/AutomationLaunchCoordinator.kt").readText()

    private fun menuProjectorSource(): String =
        sourceFile("java/com/leapsea/aibrowser/ui/automation/AutomationMenuStateProjector.kt").readText()

    private fun function(source: String, start: String, end: String): String {
        // 仅截取命名函数或 WebView client 块，避免全文件同名字符串造成宽泛 contains 假通过。
        val from = source.indexOf(start)
        require(from >= 0) { "Missing start marker: $start" }
        val to = source.indexOf(end, from)
        require(to >= 0) { "Missing end marker: $end" }
        return source.substring(from, to)
    }

    private fun branch(source: String, start: String, end: String): String = function(source, start, end)

    private fun sourceFile(path: String): File =
        listOf(File("src/main/$path"), File("app/src/main/$path")).firstOrNull(File::isFile)
            ?: error("Missing source: $path")
}
