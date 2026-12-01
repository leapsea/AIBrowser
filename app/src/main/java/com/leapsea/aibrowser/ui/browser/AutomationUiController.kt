package com.leapsea.aibrowser.ui.browser

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.view.isVisible
import com.leapsea.aibrowser.AppGraph
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.automation.autobrowse.SiteAutoBrowseEngine
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseMessage
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseQueueItem
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseState
import com.leapsea.aibrowser.domain.automation.AutomationLaunchCoordinator
import com.leapsea.aibrowser.domain.automation.AutomationLaunchFeedback
import com.leapsea.aibrowser.domain.automation.AutomationRule
import com.leapsea.aibrowser.domain.automation.AutomationSession
import com.leapsea.aibrowser.domain.automation.AvailablePageAutomation
import com.leapsea.aibrowser.domain.automation.PageAutomationRuleResolver
import com.leapsea.aibrowser.domain.automation.PendingAutomationAction
import com.leapsea.aibrowser.domain.checkin.SiteCheckInPhase
import com.leapsea.aibrowser.domain.checkin.SiteCheckInState
import com.leapsea.aibrowser.domain.miniwindow.MiniWindowSettings
import com.leapsea.aibrowser.service.AutomationKeepAliveService
import com.leapsea.aibrowser.ui.autoBrowseMessageText
import com.leapsea.aibrowser.ui.automation.AutomationMenuActionButton
import com.leapsea.aibrowser.ui.automation.AutomationMenuStateProjector
import com.leapsea.aibrowser.ui.automation.AutomationRuleControlProjection
import com.leapsea.aibrowser.ui.automation.AutomationRuleStatusProjection
import com.leapsea.aibrowser.ui.bottomsheet.BottomSheetPanel
import com.leapsea.aibrowser.ui.checkin.CheckInToastEventPolicy
import com.leapsea.aibrowser.ui.miniwindow.AutomationMiniWindowActivity
import com.leapsea.aibrowser.ui.tabs.TabSessionManager

/**
 * 浏览页自动化 UI 的唯一所有者：浮球、自动化底部面板（页面规则、签到、红包回复、PiP 常亮、小窗入口）、
 * 自动浏览队列弹框，以及自动浏览/结构化规则/签到的启动与通知权限反馈。
 *
 * 从 BrowserActivity 拆出后，Activity 只负责注册系统权限启动器、监听自动化协调器回调并转发到本类，
 * 以及在 Tab 关闭、页面来源变化、前后台切换与销毁时调用本类。自动化任务本身仍由进程级协调器拥有，
 * 本类只持有 Activity 会话级的待授权动作槽位与 UI 投影状态，不在进程重建后恢复任何待执行动作。
 * 所有 View 写入都在主线程执行；协调器回调经 runOnUiThread 后先过生命周期门再投影。
 *
 * @param floatingBall 浏览页浮球；可见性由宿主按页面与面板状态决定，本类只负责文字、背景与点击。
 * @param sessionManager 返回已装配的 TabSessionManager；数据恢复等待页返回 null。
 * @param autoBrowseEngineProvider 返回已创建的自动浏览引擎；尚未创建时返回 null。
 * @param pageIntent 按 tabId 读取页面分类结果，用于匹配结构化规则。
 * @param themeColor 解析当前主题色属性，浮球与队列行与 Activity 共用同一调色板。
 * @param isInternalHomeUrl 判断内置首页，首页不提供任何可操作的页面规则。
 * @param requestNotificationPermission 由 Activity 预先注册的通知权限启动器发起系统授权。
 * @param hideOtherPanels 打开自动化面板前收起更多菜单与 Tab 面板，三个底部弹框互斥。
 * @param onAutomationTabsChanged 活跃自动化 Tab 集合变化时通知 Tab 面板刷新机器人徽标。
 * @param onPageAutomationChanged 当前页可用 AI 任务重新解析后通知宿主更新浮球可见性。
 */
internal class AutomationUiController(
    private val activity: ComponentActivity,
    private val graph: AppGraph,
    private val floatingBall: TextView,
    private val sessionManager: () -> TabSessionManager?,
    private val autoBrowseEngineProvider: () -> SiteAutoBrowseEngine?,
    private val pageIntent: (String) -> String?,
    private val themeColor: (Int) -> Int,
    private val isInternalHomeUrl: (String) -> Boolean,
    private val requestNotificationPermission: () -> Unit,
    private val hideOtherPanels: () -> Unit,
    private val onAutomationTabsChanged: (Set<String>) -> Unit,
    private val onPageAutomationChanged: () -> Unit,
) {
    private val automationMenuOverlay: FrameLayout = activity.findViewById(R.id.automation_menu_overlay)
    // 底部弹框内容 Group 为公共组件，宿主据此统一投影边缘偏好。
    val automationMenuPanel: BottomSheetPanel = activity.findViewById(R.id.automation_menu_panel)
    private val automationMenuStatus: TextView = activity.findViewById(R.id.automation_menu_status)
    private val automationMenuReadingRow: LinearLayout = activity.findViewById(R.id.automation_menu_reading_row)
    private val automationMenuReadingTitle: TextView = activity.findViewById(R.id.automation_menu_reading_title)
    private val automationMenuReadingSuffix: TextView = activity.findViewById(R.id.automation_menu_reading_suffix)
    private val automationRuleSwitch: Switch = activity.findViewById(R.id.automation_rule_switch)
    // 签到行不依赖当前 URL，因此即使页面规则不存在也需要在首帧绑定完成。
    private val automationCheckInSwitch: Switch = activity.findViewById(R.id.automation_menu_check_in_switch)
    private val automationRedEnvelopeReplySwitch: Switch = activity.findViewById(R.id.automation_menu_red_envelope_reply_switch)
    private val automationQueueButton: AutomationMenuActionButton = activity.findViewById(R.id.automation_menu_queue_button)
    private val automationPipKeepScreenOnSwitch: Switch = activity.findViewById(R.id.automation_menu_pip_keep_screen_on_switch)
    private val automationMiniWindowButton: AutomationMenuActionButton = activity.findViewById(R.id.automation_menu_mini_window_button)
    // 队列弹框及其内容容器只在弹框显示期间持有，关闭或销毁时一并置空。
    private var autoBrowseQueueDialog: AlertDialog? = null
    private var autoBrowseQueueContainer: LinearLayout? = null
    private var autoBrowseQueueEmpty: TextView? = null
    // 最近一次解析出的当前页可用自动化；规则开关的开启动作据此分派。
    private var availablePageAutomation: AvailablePageAutomation? = null
    // 当前 Tab 是否有运行中的任务（含签到）；任务运行期间离开站点也保留浮球作为控制入口。
    private var currentTabTaskActive = false
    // 程序投影各开关时置位，阻止监听器把投影误当作用户操作。
    private var bindingAutomationSwitch = false
    private var bindingCheckInSwitch = false
    private var bindingRedEnvelopeReplySwitch = false
    private var bindingPipKeepScreenOnSwitch = false
    // 尚未启动的 NodeLoc 会话也可预先选择；任务结束后必须清零，不能跨会话复用授权。
    private var pendingRedEnvelopeReplyEnabled = false
    private var checkInToast: Toast? = null
    private val checkInToastEvents = CheckInToastEventPolicy()
    private var checkInUiAlive = false
    private var checkInBusyHydrated = false
    private val coordinator get() = graph.sessionCoordinator
    private val autoBrowseCoordinator get() = graph.autoBrowseCoordinator
    /** 权限槽位和网络二次校验属于 Activity 会话，进程重建后不恢复待执行动作。 */
    private val automationLaunchCoordinator by lazy(::createAutomationLaunchCoordinator)

    // 调用方均在 TabSessionManager 装配后进入；未装配时 requireNotNull 与原 lateinit 访问同样立即失败。
    private val tabManagerReady: Boolean get() = sessionManager() != null
    private val tabManager: TabSessionManager get() = requireNotNull(sessionManager())
    private val autoBrowseEngine: SiteAutoBrowseEngine get() = requireNotNull(autoBrowseEngineProvider())

    init {
        // 首帧尚未收到自动化状态时也先应用背景 alpha，避免短暂显示 XML 的全不透明填充。
        updateFloatingBallBackground(active = false)
    }

    /** 当前页有可执行的 AI 任务，或当前 Tab 正在运行任务。 */
    val hasPageAutomation: Boolean
        get() = availablePageAutomation != null

    val isCurrentTabTaskActive: Boolean
        get() = currentTabTaskActive

    /** 自动化面板是否可见；返回键据此决定先收起面板。 */
    val isMenuVisible: Boolean
        get() = automationMenuOverlay.isVisible

    /** 只在浏览器完成装配后安装监听；恢复等待页不允许打开面板或触发自动化。 */
    @SuppressLint("ClickableViewAccessibility")
    fun bind() {
        automationMenuOverlay.setOnClickListener { hideAutomationMenu() }
        automationMenuPanel.setOnClickListener { /* Keep menu open. */ }
        automationMiniWindowButton.setOnClickListener { openAutomationMiniWindow() }
        automationQueueButton.setOnClickListener { showAutoBrowseQueue() }
        automationCheckInSwitch.setOnCheckedChangeListener { _, enabled ->
            if (!bindingCheckInSwitch) setCurrentPageCheckInEnabled(enabled)
        }
        automationRedEnvelopeReplySwitch.setOnCheckedChangeListener { _, enabled ->
            if (!bindingRedEnvelopeReplySwitch) setCurrentPageRedEnvelopeReplyEnabled(enabled)
        }
        automationPipKeepScreenOnSwitch.setOnCheckedChangeListener { _, enabled ->
            if (!bindingPipKeepScreenOnSwitch) savePipKeepScreenOn(enabled)
        }
        automationRuleSwitch.setOnCheckedChangeListener { _, checked ->
            if (!bindingAutomationSwitch) setCurrentPageAutomationEnabled(checked)
        }
        // 浮球点击打开面板；拖动由触摸监听器在浏览页根布局内处理并吸附边缘。
        val root = activity.findViewById<FrameLayout>(R.id.browser_root)
        floatingBall.setOnClickListener { showAutomationMenu() }
        floatingBall.setOnTouchListener(FloatingBallTouchListener(root))
    }

    /** 打开签到投影门并订阅签到协调器；必须在浏览器装配完成后调用，与 [destroy] 成对。 */
    fun start() {
        checkInUiAlive = true
        graph.siteCheckInCoordinator.addListener(siteCheckInStateListener)
    }

    /** 以协调器当前快照刷新整个面板与浮球。 */
    fun refresh() {
        refreshAutomationUi(coordinator.activeSessions(), autoBrowseCoordinator.currentState())
    }

    /** 自动浏览结束即清零红包预选，再刷新面板与可能打开着的队列弹框。 */
    fun onAutoBrowseStateChanged(state: AutoBrowseState) {
        if (!state.active) pendingRedEnvelopeReplyEnabled = false
        refreshAutomationUi(coordinator.activeSessions(), state)
        renderAutoBrowseQueue(state)
    }

    /** Tab 关闭时撤销绑定在该 Tab 上的待授权动作与正在运行的签到。 */
    fun onTabClosed(tabId: String) {
        automationLaunchCoordinator.pendingActionForTab(tabId)?.let(automationLaunchCoordinator::cancel)
        if (graph.siteCheckInCoordinator.currentState().sourceTabId == tabId) {
            graph.siteCheckInCoordinator.cancel()
        }
    }

    /**
     * 页面销毁不取消签到；只解除 UI 观察者，后台的一次性任务仍由 Coordinator 管理。
     * 先关闭投影门再撤销 Toast/监听器，保证已经排队的回调不会触碰销毁中的窗口。
     */
    fun destroy() {
        automationLaunchCoordinator.clear()
        autoBrowseQueueDialog?.dismiss()
        autoBrowseQueueDialog = null
        autoBrowseQueueContainer = null
        autoBrowseQueueEmpty = null
        checkInUiAlive = false
        checkInToast?.cancel()
        checkInToast = null
        graph.siteCheckInCoordinator.removeListener(siteCheckInStateListener)
    }

    /**
     * 该监听器更新面板与 Toast 投影，不拥有签到任务。显式保留为独立实例，
     * 这样 onDestroy 可以按引用移除，避免 Coordinator 持有已销毁的 BrowserActivity。
     */
    private val siteCheckInStateListener = com.leapsea.aibrowser.automation.checkin.SiteCheckInCoordinator.Listener { state ->
        // Coordinator 可能在 Activity 销毁后才投递主线程任务，生命周期门必须先于任何 Toast 或 View 投影。
        activity.runOnUiThread {
            if (!checkInUiAlive) return@runOnUiThread
            // 首次回放只建去重快照；后续阶段/终态变化才显示一次长提示。
            if (checkInToastEvents.shouldShowState(state)) showCheckInLongToast(checkInStateText(state))
            refreshAutomationUi(coordinator.activeSessions(), autoBrowseCoordinator.currentState())
        }
    }

    /** 来源页面变化即撤销绑定旧 URL 的签到授权（待授权或运行中）；返回是否发生了撤销。 */
    fun cancelCheckInForSourceChange(tabId: String, observedUrl: String?): Boolean {
        val pending = automationLaunchCoordinator.pendingActionForTab(tabId) as? PendingAutomationAction.StartNodeLocCheckIn
        val pendingCancelled = (pending != null) && (pending.pageUrl != observedUrl)
        if (pendingCancelled) {
            automationLaunchCoordinator.cancel(pending)
            checkInToast?.cancel()
        }
        // SPA 的 history 变化可能没有 onPageStarted；来源 URL 不一致仍视为用户切换了页面。
        val activeCancelled = graph.siteCheckInCoordinator.currentState()
            .takeIf { it.active && (it.sourceTabId == tabId) && (it.sourcePageUrl != observedUrl) }
            ?.let { graph.siteCheckInCoordinator.cancel(); true } ?: false
        if (pendingCancelled || activeCancelled) {
            // pending 取消不会触发 Coordinator listener，必须主动重新投影当前两个 Switch。
            refreshAutomationUi(coordinator.activeSessions(), autoBrowseCoordinator.currentState())
        }
        return pendingCancelled || activeCancelled
    }

    /**
     * 领域协调器只看到端口：Android 权限、前台服务与 Toast 仍由浏览页 UI 层（本类与宿主 Activity）适配。
     * 具体启动方法会重验 Tab、URL 和规则，不相信权限提交时的旧快照。
     */
    @SuppressLint("InlinedApi")
    private fun createAutomationLaunchCoordinator(): AutomationLaunchCoordinator = AutomationLaunchCoordinator(
        notificationPermissionRequired = ::notificationPermissionRequired,
        networkAvailable = { graph.automationNetworkGuard.canStartAutomation() },
        requestNotificationPermission = requestNotificationPermission,
        startNodeLocAutoBrowse = ::startAutoBrowseAfterPermission,
        startStructuredRule = ::startStructuredRuleAfterPermission,
        startNodeLocCheckIn = ::startCheckInAfterPermission,
        onFeedback = ::handleAutomationLaunchFeedback,
        onStateInvalidated = {
            refreshAutomationUi(coordinator.activeSessions(), autoBrowseCoordinator.currentState())
        },
    )

    /** 打开面板前先按最新协调器快照刷新，避免短暂显示上一次的开关状态。 */
    fun showAutomationMenu() {
        hideOtherPanels()
        refreshAutomationUi(coordinator.activeSessions(), autoBrowseCoordinator.currentState())
        automationMenuOverlay.visibility = View.VISIBLE
    }

    /** 只隐藏面板，不改变任何任务或待授权动作。 */
    fun hideAutomationMenu() {
        automationMenuOverlay.visibility = View.GONE
    }

    /** 小窗只承载已有任务；设备不支持 PiP 或没有活跃任务时只给出提示。 */
    private fun openAutomationMiniWindow() {
        if (!AutomationMiniWindowActivity.isSupported(activity)) {
            toast(getString(R.string.automation_mini_window_unavailable))
            return
        }
        if (graph.automationTaskStatusPublisher.currentOverview().tasks.isEmpty()) {
            toast(getString(R.string.automation_mini_window_no_active_task))
            refreshAutomationUi(coordinator.activeSessions(), autoBrowseCoordinator.currentState())
            return
        }
        hideAutomationMenu()
        activity.startActivity(AutomationMiniWindowActivity.createIntent(activity))
    }

    /**
     * 此开关只修改 PiP 偏好；AutomationMiniWindowActivity 仍是唯一能实际持有 FLAG_KEEP_SCREEN_ON 的页面。
     * 保存失败后重新读取仓储，不能保留未落盘的视觉状态或误报成功。
     */
    private fun savePipKeepScreenOn(enabled: Boolean) {
        runCatching {
            graph.miniWindowSettingsRepository.save(MiniWindowSettings(enabled))
        }.onSuccess {
            renderPipKeepScreenOnSetting(MiniWindowSettings(enabled))
            toast(
                getString(
                    if (enabled) R.string.pip_keep_screen_on_enabled_toast
                    else R.string.pip_keep_screen_on_disabled_toast,
                ),
            )
        }.onFailure {
            // 提交失败只允许显示持久化的真实值，避免下次进入 PiP 时行为与开关不一致。
            renderPipKeepScreenOnSetting()
            toast(getString(R.string.pip_keep_screen_on_save_failed))
        }
    }

    /**
     * 自动化面板始终展示该偏好，即使当前没有任务或设备不支持 PiP；禁用仅表示当前设备不能进入小窗。
     */
    fun renderPipKeepScreenOnSetting(settings: MiniWindowSettings = graph.miniWindowSettingsRepository.load()) {
        bindingPipKeepScreenOnSwitch = true
        automationPipKeepScreenOnSwitch.isChecked = settings.keepScreenOnInPictureInPicture
        bindingPipKeepScreenOnSwitch = false
        automationPipKeepScreenOnSwitch.isEnabled = AutomationMiniWindowActivity.isSupported(activity)
        automationPipKeepScreenOnSwitch.contentDescription = getString(
            R.string.pip_keep_screen_on_switch_description,
            getString(
                if (settings.keepScreenOnInPictureInPicture) R.string.pip_keep_screen_on_enabled
                else R.string.pip_keep_screen_on_disabled,
            ),
        )
    }

    /** 队列弹框同一时刻只保留一个实例；内容随自动浏览状态回调实时重建。 */
    private fun showAutoBrowseQueue() {
        hideAutomationMenu()
        autoBrowseQueueDialog?.dismiss()
        val content = activity.layoutInflater.inflate(R.layout.dialog_auto_browse_queue, null)
        val container = content.findViewById<LinearLayout>(R.id.automation_queue_container)
        val empty = content.findViewById<TextView>(R.id.automation_queue_empty)
        val state = autoBrowseCoordinator.currentState()
        val dialog = AlertDialog.Builder(activity)
            .setTitle(getString(R.string.automation_queue_title, state.upcomingTopics.size))
            .setView(content)
            .setNegativeButton(R.string.bookmark_dialog_close, null)
            .create()
        autoBrowseQueueDialog = dialog
        autoBrowseQueueContainer = container
        autoBrowseQueueEmpty = empty
        dialog.setOnDismissListener {
            if (autoBrowseQueueDialog === dialog) {
                autoBrowseQueueDialog = null
                autoBrowseQueueContainer = null
                autoBrowseQueueEmpty = null
            }
        }
        renderAutoBrowseQueue(state)
        dialog.show()
    }

    /** 弹框未显示时直接返回；显示期间每次状态变化整体重建行，序号与“下一个”标记随之更新。 */
    fun renderAutoBrowseQueue(state: AutoBrowseState) {
        val dialog = autoBrowseQueueDialog ?: return
        val container = autoBrowseQueueContainer ?: return
        val empty = autoBrowseQueueEmpty ?: return
        val topics = state.upcomingTopics
        dialog.setTitle(getString(R.string.automation_queue_title, topics.size))
        container.removeAllViews()
        empty.visibility = if (topics.isEmpty()) View.VISIBLE else View.GONE
        if (topics.isEmpty()) {
            container.addView(empty)
            return
        }
        topics.forEachIndexed { index, topic ->
            if (index > 0) {
                container.addView(
                    View(activity).apply { setBackgroundColor(getColor(R.color.divider)) },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)),
                )
            }
            container.addView(autoBrowseQueueRow(index, topic))
        }
    }

    /** 队列行左侧为序号，右侧为最多两行的主题标题；首行额外标注“下一个”。 */
    private fun autoBrowseQueueRow(index: Int, topic: AutoBrowseQueueItem): View =
        LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            minimumHeight = dp(58)
            setPadding(dp(4), dp(8), dp(4), dp(8))
            addView(
                TextView(activity).apply {
                    text = (index + 1).toString()
                    gravity = android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL
                    setTextColor(themeColor(R.attr.appPrimaryColor))
                    textSize = 14f
                    setTypeface(typeface, Typeface.BOLD)
                },
                LinearLayout.LayoutParams(dp(36), LinearLayout.LayoutParams.MATCH_PARENT),
            )
            addView(
                LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(
                        TextView(activity).apply {
                            text = topic.title
                            maxLines = 2
                            ellipsize = android.text.TextUtils.TruncateAt.END
                            setTextColor(getColor(R.color.text_primary))
                            textSize = 15f
                        },
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ),
                    )
                    if (index == 0) {
                        addView(
                            TextView(activity).apply {
                                setText(R.string.automation_queue_next)
                                setTextColor(themeColor(R.attr.appPrimaryColor))
                                textSize = 12f
                            },
                            LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                            ).apply { topMargin = dp(2) },
                        )
                    }
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            setBackgroundResource(android.R.drawable.list_selector_background)
        }

    /** 自动浏览全局单实例；其他 Tab 正在运行时拒绝并刷新面板，而不是抢占来源 Tab。 */
    private fun startAutoBrowse() {
        if (!ensureAutomationNetworkAvailable()) return
        val tab = tabManager.activeTab() ?: return
        val state = autoBrowseCoordinator.currentState()
        if (state.active && state.tabId != tab.id) {
            toast(getString(R.string.automation_node_loc_other_tab))
            refreshAutomationUi(coordinator.activeSessions(), state)
            return
        }
        submitAutomationAction(PendingAutomationAction.StartNodeLocAutoBrowse(tab.id))
    }

    /** 权限回调后重验 Tab 与 NodeLoc 页面，再启动引擎并提升为前台服务。 */
    private fun startAutoBrowseAfterPermission(tabId: String) {
        val tab = tabManager.findTab(tabId) ?: return
        val state = autoBrowseCoordinator.currentState()
        if (state.active) return
        val currentUrl = tab.webView.url ?: tab.url
        if (!PageAutomationRuleResolver.isNodeLocPage(currentUrl)) {
            automationStartCancelledForChangedPage()
            return
        }
        autoBrowseEngine.start(
            tabId = tab.id,
            groupId = tab.groupId,
            webView = tab.webView,
            redEnvelopeReplyEnabled = pendingRedEnvelopeReplyEnabled,
        )
        // Service 仅托管本进程已经启动的任务；不得把 Tab、URL 或规则等 extras 变成跨进程恢复通道。
        val serviceIntent = Intent(activity, AutomationKeepAliveService::class.java).apply {
            action = AutomationKeepAliveService.ACTION_START_AUTO_BROWSE
        }
        activity.startForegroundService(serviceIntent)
    }

    /** 结构化规则需要已加载的页面 URL；未加载完成时提示用户稍后重试。 */
    private fun startStructuredRule(rule: AutomationRule) {
        if (!ensureAutomationNetworkAvailable()) return
        val tab = tabManager.activeTab() ?: return
        if (tab.webView.url == null) return toast(getString(R.string.automation_page_not_loaded))
        submitAutomationAction(PendingAutomationAction.StartStructuredRule(tab.id, rule.id))
    }

    /** 权限回调后按当前 URL 与页面分类重新匹配规则，规则 ID 不一致即视为页面已变化。 */
    private fun startStructuredRuleAfterPermission(
        tabId: String,
        ruleId: String,
    ) {
        val tab = tabManager.findTab(tabId) ?: return
        val currentUrl = tab.webView.url ?: tab.url
        val intent = pageIntent(tab.id) ?: "general"
        val rule = runCatching { graph.automationRepository.findMatchingRule(currentUrl, intent) }
            .getOrNull()
            ?.takeIf { it.id == ruleId }
        if (rule == null) {
            automationStartCancelledForChangedPage()
            return
        }
        if (coordinator.currentSession(tab.id)?.active == true) return
        tab.automationEngine.start(rule, currentUrl)
        // 此 Intent 只提升现存会话为前台服务，进程被 kill 后不能依靠 extras 重新执行规则。
        // 系统重投递 Action 时新进程 Coordinator 为空，Service 会按空态协议自停而不重建规则。
        val serviceIntent = Intent(activity, AutomationKeepAliveService::class.java).apply {
            action = AutomationKeepAliveService.ACTION_START
        }
        activity.startForegroundService(serviceIntent)
        toast(getString(R.string.automation_rule_started, rule.name))
    }

    /** 所有启动动作统一提交给协调器，由其完成通知权限与网络二次校验。 */
    private fun submitAutomationAction(action: PendingAutomationAction) {
        automationLaunchCoordinator.submit(action)
    }

    /** 签到开关的用户操作入口：关闭撤销本 Tab 的待授权或运行中签到，开启提交新的签到请求。 */
    private fun setCurrentPageCheckInEnabled(enabled: Boolean) {
        val tab = tabManager.activeTab() ?: return
        if (!enabled) {
            // 关闭仅撤销当前 Tab 的授权或任务，不能影响同进程的自动浏览和其他 Tab。
            (automationLaunchCoordinator.pendingActionForTab(tab.id) as? PendingAutomationAction.StartNodeLocCheckIn)
                ?.let {
                    // 仅签到待授权被用户撤销时取消对应提示，其他单槽动作不得被签到 UI 清理。
                    automationLaunchCoordinator.cancel(it)
                    checkInToast?.cancel()
                }
            if (graph.siteCheckInCoordinator.currentState().takeIf { it.active }?.sourceTabId == tab.id) {
                graph.siteCheckInCoordinator.cancel()
            }
            refreshAutomationUi(coordinator.activeSessions(), autoBrowseCoordinator.currentState())
            return
        }
        val pageUrl = tab.webView.url ?: tab.url
        // 只在当前完成页捕获 URL；权限弹窗返回后必须用同一字符串重验，禁止放宽为同 host。
        if (!PageAutomationRuleResolver.isNodeLocPage(pageUrl)) return
        if (!graph.automationNetworkGuard.canStartAutomation()) {
            // 用户主动打开签到时网络失败必须即时闭环，不借普通网络监听器反复提示。
            showCheckInLongToast(getString(R.string.automation_check_in_network_unavailable))
            refreshAutomationUi(coordinator.activeSessions(), autoBrowseCoordinator.currentState())
            return
        }
        // 协调器持有 Activity 会话级单槽门；已有其他待授权动作时不得覆盖其用户意图。
        submitAutomationAction(PendingAutomationAction.StartNodeLocCheckIn(tab.id, tab.groupId, pageUrl))
    }

    /** 权限通过后再次核对 Tab、分组与 URL，全部一致才请求签到并启动前台服务托管。 */
    private fun startCheckInAfterPermission(action: PendingAutomationAction.StartNodeLocCheckIn) {
        val tab = tabManager.findTab(action.tabId)
        // 仅 findTab 不足以证明用户仍在原页面，activeTabId 也必须匹配。
        val currentUrl = tab?.webView?.url ?: tab?.url
        // 权限回调可能发生在切换或导航之后；四项上下文必须仍精确匹配原始用户意图。
        if (
            tab == null || tabManager.activeTabId != action.tabId || tab.groupId != action.groupId ||
            currentUrl != action.pageUrl || !PageAutomationRuleResolver.isNodeLocPage(currentUrl)
        ) {
            automationStartCancelledForChangedPage()
            return
        }
        // 授权期间网络断开或另一 Tab 已启动时，拒绝执行而不建立后台等待队列。
        if (graph.siteCheckInCoordinator.currentState().active) return
        // Coordinator 仍负责同 group 的 boundary；这里不访问当前 WebView DOM，也不复制其 Cookie。
        val requestId = graph.siteCheckInCoordinator.request(
            targetGroupId = action.groupId,
            sourceTabId = action.tabId,
            sourcePageUrl = action.pageUrl,
        ) ?: return
        runCatching {
            activity.startForegroundService(Intent(activity, AutomationKeepAliveService::class.java).apply {
                this.action = AutomationKeepAliveService.ACTION_START_SITE_CHECK_IN
            })
        }.onFailure {
            // 未获得前台服务托管时立即结束本次请求，不能留下一个后台无法维持的 active 状态。
            graph.siteCheckInCoordinator.finish(requestId, com.leapsea.aibrowser.domain.checkin.SiteCheckInResult.HOST_UNAVAILABLE)
        }
    }

    /** 授权期间页面已变化：放弃本次启动并刷新面板，提示用户在新页面重新开启。 */
    private fun automationStartCancelledForChangedPage() {
        toast(getString(R.string.automation_page_changed_before_permission))
        refreshAutomationUi(coordinator.activeSessions(), autoBrowseCoordinator.currentState())
    }

    /** 启动前的即时网络门；协调器在权限返回后还会再校验一次。 */
    private fun ensureAutomationNetworkAvailable(): Boolean {
        if (graph.automationNetworkGuard.canStartAutomation()) return true
        toast(getString(R.string.automation_network_unavailable))
        refreshAutomationUi(coordinator.activeSessions(), autoBrowseCoordinator.currentState())
        return false
    }

    /** 页面规则开关的用户操作入口：关闭停止本 Tab 的任务，开启按当前可用自动化类型分派。 */
    private fun setCurrentPageAutomationEnabled(enabled: Boolean) {
        val tab = tabManager.activeTab() ?: return
        if (!enabled) {
            automationLaunchCoordinator.pendingActionForTab(tab.id)?.let(automationLaunchCoordinator::cancel)
            if (autoBrowseCoordinator.currentState().takeIf { it.active }?.tabId == tab.id) {
                autoBrowseEngine.stop()
            }
            if (coordinator.currentSession(tab.id)?.active == true) {
                coordinator.pause(tab.id, "PAUSED_FROM_FLOATING_CONTROL")
            }
            return
        }
        when (val automation = availablePageAutomation) {
            AvailablePageAutomation.NodeLocAutoBrowse -> startAutoBrowse()
            is AvailablePageAutomation.StructuredRule -> startStructuredRule(automation.rule)
            null -> {
                toast(getString(R.string.automation_no_available_rule))
                refreshAutomationUi(coordinator.activeSessions(), autoBrowseCoordinator.currentState())
            }
        }
    }

    /**
     * 将菜单操作限制在当前 NodeLoc 上下文。
     * 空闲时只暂存下一次启动意图；运行时才修改 Coordinator，避免把 UI 偏好误写成全局站点设置。
     */
    private fun setCurrentPageRedEnvelopeReplyEnabled(enabled: Boolean) {
        val tab = tabManager.activeTab() ?: return
        val pageUrl = tab.webView.url ?: tab.url
        if (!PageAutomationRuleResolver.isNodeLocPage(pageUrl)) return
        val state = autoBrowseCoordinator.currentState()
        if (state.active) {
            // 全局自动浏览只允许来源 Tab 修改，避免另一标签页的菜单改变正在阅读的授权。
            if (state.tabId != tab.id) {
                refreshAutomationUi(coordinator.activeSessions(), state)
                return
            }
            autoBrowseCoordinator.setRedEnvelopeReplyEnabled(enabled)
        } else {
            // 该预选项只用于下一次由当前页启动的自动浏览；不是站点级或持久化设置。
            pendingRedEnvelopeReplyEnabled = enabled
            refreshAutomationUi(coordinator.activeSessions(), state)
        }
    }

    /** Android 13 起前台服务通知需要运行时授权，未授予时由协调器先发起权限请求。 */
    private fun notificationPermissionRequired(): Boolean =
        Build.VERSION.SDK_INT >= 33 &&
            activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

    /** 将协调器的语义反馈映射为本地化 UI，不在 Activity 里重复权限或网络规则。 */
    private fun handleAutomationLaunchFeedback(feedback: AutomationLaunchFeedback) {
        when (feedback) {
            AutomationLaunchFeedback.CheckInPermissionPending -> {
                showCheckInLongToast(getString(R.string.automation_check_in_permission_pending))
            }
            is AutomationLaunchFeedback.NotificationPermissionDenied -> {
                val message = getString(R.string.automation_notification_permission_denied)
                if (feedback.checkIn) showCheckInLongToast(message) else toast(message)
            }
            is AutomationLaunchFeedback.NetworkUnavailable -> {
                if (feedback.checkIn) {
                    showCheckInLongToast(getString(R.string.automation_check_in_network_unavailable))
                } else {
                    toast(getString(R.string.automation_network_unavailable))
                }
            }
            AutomationLaunchFeedback.ClearCheckInPermissionFeedback -> checkInToast?.cancel()
        }
    }

    /** 系统权限结果只交给协调器消费，迟到结果由其 NoPending 分支安全处理。 */
    fun handleNotificationPermissionResult(granted: Boolean) {
        automationLaunchCoordinator.onNotificationPermissionResult(granted)
    }

    /** 以一次投影同时刷新签到、红包、PiP、小窗、队列入口、浮球与页面规则开关。 */
    fun refreshAutomationUi(
        sessions: List<AutomationSession>,
        autoBrowseState: AutoBrowseState,
    ) {
        val currentTabId = if (tabManagerReady) tabManager.activeTabId else null
        val checkInState = graph.siteCheckInCoordinator.currentState()
        val menuOverview = AutomationMenuStateProjector.projectOverview(
            currentTabId = currentTabId,
            sessions = sessions,
            autoBrowseState = autoBrowseState,
            checkInState = checkInState,
        )
        if (tabManagerReady) {
            tabManager.updateAutomationPinnedTabs(menuOverview.activeTabIds)
        }
        // 页面规则可能因首页或断网提前返回，但签到入口始终可见且独立于当前页面规则。
        // 先投影签到再处理规则早退，保证 Coordinator 的终态不会被无可用规则页面吞掉。
        renderCheckInMenuState(checkInState)
        onAutomationTabsChanged(menuOverview.activeTabIds)
        renderRedEnvelopeReplyMenuState(autoBrowseState, currentTabId)
        renderPipKeepScreenOnSetting()
        automationMiniWindowButton.visibility = if (menuOverview.hasAnyActiveTask) View.VISIBLE else View.GONE
        automationMiniWindowButton.isEnabled = AutomationMiniWindowActivity.isSupported(activity)
        automationMiniWindowButton.alpha = if (automationMiniWindowButton.isEnabled) 1f else 0.38f
        automationQueueButton.visibility = if (menuOverview.queueVisible) View.VISIBLE else View.GONE
        automationQueueButton.setText(getString(
            R.string.automation_queue_action,
            menuOverview.queueSize,
        ))
        floatingBall.setText(
            if (menuOverview.floatingBallActive) R.string.floating_ball_active else R.string.floating_ball_idle,
        )
        floatingBall.contentDescription = getString(R.string.automation_menu_open)
        updateFloatingBallBackground(menuOverview.floatingBallActive)
        val activeUrl = currentTabId?.let(tabManager::findTab)?.let { it.webView.url ?: it.url }
        // 首页必须在解析会话前短路；旧会话不能让内建首页出现可操作规则。
        availablePageAutomation = if (activeUrl != null && isInternalHomeUrl(activeUrl)) null else {
            resolveAvailablePageAutomation(
                currentTabId = currentTabId,
                ruleActive = menuOverview.ruleActive,
                autoBrowseActive = menuOverview.autoBrowseActive,
            )
        }
        currentTabTaskActive = menuOverview.floatingBallActive
        onPageAutomationChanged()
        val automation = availablePageAutomation
        if (automation == null) {
            automationRuleSwitch.visibility = View.GONE
            // 无规则页面同样不能保留 AutoBrowse 的专用三段式状态。
            renderAutomationMenuStatus(statusText = getString(R.string.automation_no_available_rule))
            return
        }
        val awaitingNotificationPermission = currentTabId
            ?.let(automationLaunchCoordinator::pendingActionForTab)
            ?.let { it !is PendingAutomationAction.StartNodeLocCheckIn } == true
        renderAutomationRuleControl(
            automation = automation,
            projection = AutomationMenuStateProjector.projectRuleControl(
                overview = menuOverview,
                automation = automation,
                awaitingNotificationPermission = awaitingNotificationPermission,
                networkAvailable = graph.automationNetworkGuard.canStartAutomation(),
            ),
        )
    }

    /** View 适配器只负责本地化和原子写入，不重新解释投影器的竞争规则。 */
    private fun renderAutomationRuleControl(
        automation: AvailablePageAutomation,
        projection: AutomationRuleControlProjection,
    ) {
        val name = automationDisplayName(automation)
        automationRuleSwitch.visibility = View.VISIBLE
        automationRuleSwitch.text = name
        automationRuleSwitch.isEnabled = projection.enabled
        bindingAutomationSwitch = true
        automationRuleSwitch.isChecked = projection.checked
        bindingAutomationSwitch = false
        val statusText = when (projection.status) {
            AutomationRuleStatusProjection.NetworkUnavailable -> getString(R.string.automation_network_unavailable)
            is AutomationRuleStatusProjection.AutoBrowse -> autoBrowseMessageText(projection.status.message)
            AutomationRuleStatusProjection.RuleRunning -> getString(R.string.automation_rule_running, name)
            AutomationRuleStatusProjection.AwaitingNotificationPermission -> getString(
                R.string.automation_notification_permission_pending,
                name,
            )
            AutomationRuleStatusProjection.NodeLocBusyElsewhere -> getString(R.string.automation_node_loc_other_tab)
            AutomationRuleStatusProjection.Available -> getString(R.string.automation_available_rule, name)
        }
        val autoBrowseMessage = (projection.status as? AutomationRuleStatusProjection.AutoBrowse)?.message
        // 非当前 Tab 的会话不会产生 AutoBrowse 状态，因此不能借其 ReadingTopic 填充当前面板。
        renderAutomationMenuStatus(message = autoBrowseMessage, statusText = statusText)
    }

    /**
     * 阅读状态把可省略的标题隔离在中间槽位，保证剩余秒数在窄屏上始终完整可见。
     * 行容器承担完整无障碍文案，避免视觉截断后的子节点向辅助服务泄漏不完整标题。
     */
    private fun renderAutomationMenuStatus(message: AutoBrowseMessage? = null, statusText: CharSequence) {
        val reading = message as? AutoBrowseMessage.ReadingTopic
        automationMenuStatus.visibility = if (reading == null) View.VISIBLE else View.GONE
        automationMenuReadingRow.visibility = if (reading == null) View.GONE else View.VISIBLE
        if (reading == null) {
            automationMenuStatus.text = statusText
            return
        }
        automationMenuReadingTitle.text = reading.title
        automationMenuReadingSuffix.text = getString(
            R.string.automation_menu_reading_suffix,
            reading.seconds,
        )
        automationMenuReadingRow.contentDescription = autoBrowseMessageText(reading)
    }

    /**
     * 红包开关与签到并列展示，但状态只服从自动浏览会话。
     * 其他 Tab 只能观察，不能撤销来源 Tab 已获得的网页写入授权。
     * 计数只在已开启时合并进标题，关闭、断网和会话结束均不泄漏上一会话的结果。
     */
    private fun renderRedEnvelopeReplyMenuState(state: AutoBrowseState, currentTabId: String?) {
        if (!tabManagerReady) return
        val tab = tabManager.activeTab()
        val pageUrl = tab?.webView?.url ?: tab?.url
        val eligible = tab != null && PageAutomationRuleResolver.isNodeLocPage(pageUrl)
        automationRedEnvelopeReplySwitch.visibility = if (eligible) View.VISIBLE else View.GONE
        if (!eligible) return
        val ownedSession = state.active && state.tabId == currentTabId
        val sessionRunningElsewhere = state.active && !ownedSession
        val networkAvailable = graph.automationNetworkGuard.canStartAutomation()
        if (!networkAvailable) {
            // 断网不是可恢复的待启动意图：网络恢复后必须由用户再次明确开启。
            pendingRedEnvelopeReplyEnabled = false
            // 来源会话还未被网络守卫终止时，同步撤销网页写入授权，避免恢复网络后自动重开。
            if (ownedSession && state.redEnvelopeReplyEnabled) {
                autoBrowseCoordinator.setRedEnvelopeReplyEnabled(false)
            }
        }
        val requestedEnabled = if (ownedSession) {
            state.redEnvelopeReplyEnabled
        } else {
            pendingRedEnvelopeReplyEnabled
        }
        bindingRedEnvelopeReplySwitch = true
        // 离线的当前帧也必须先投影为关闭，不能等待 Coordinator 的异步状态回调。
        automationRedEnvelopeReplySwitch.isChecked = networkAvailable && requestedEnabled
        // 非来源 Tab 只能查看状态，不能撤销另一个 Tab 正在使用的自动化授权。
        automationRedEnvelopeReplySwitch.isEnabled = networkAvailable && !sessionRunningElsewhere
        bindingRedEnvelopeReplySwitch = false
        val enabled = automationRedEnvelopeReplySwitch.isChecked
        // 开启前的预选和来源 Tab 的活跃会话都从零开始展示本次计数；其他状态固定回退基础标题。
        val showClaimedCount = enabled && networkAvailable
        automationRedEnvelopeReplySwitch.text = if (showClaimedCount) {
            getString(R.string.automation_red_envelope_reply_switch_with_count, state.redEnvelopeReplyCount)
        } else {
            getString(R.string.automation_red_envelope_reply_switch)
        }
        automationRedEnvelopeReplySwitch.contentDescription = if (enabled) {
            getString(R.string.automation_red_envelope_reply_switch_enabled_description, state.redEnvelopeReplyCount)
        } else {
            getString(R.string.automation_red_envelope_reply_switch_disabled_description)
        }
    }

    /** 运行中使用自动化强调色，空闲使用主题主色；透明度由 ChromeTransparencyPolicy 统一决定。 */
    private fun updateFloatingBallBackground(active: Boolean) {
        // 背景仍是同一个 GradientDrawable，不能改用 View.alpha 以免文字和阴影降低对比度。
        val background = floatingBall.background.mutate() as GradientDrawable
        background.setColor(
            ChromeTransparencyPolicy.floatingBallBackgroundColor(
                if (active) getColor(R.color.automation_active)
                else themeColor(R.attr.appPrimaryColor),
            ),
        )
    }

    /** 签到开关只对当前 HTTPS NodeLoc 页面可见，checked 只投影本 Tab 的运行或待授权状态。 */
    private fun renderCheckInMenuState(state: SiteCheckInState) {
        if (!tabManagerReady) return
        val tab = tabManager.activeTab()
        // URL 由当前 Tab 的真实 WebView 优先提供，恢复记录只作为尚未完成加载时的后备。
        val pageUrl = tab?.let { it.webView.url ?: it.url }
        // 签到仅对当前 HTTPS NodeLoc 页面开放；其他网页绝不显示可误触的公开动作开关。
        val eligible = tab != null && PageAutomationRuleResolver.isNodeLocPage(pageUrl)
        if (!state.active) checkInToastEvents.clearBusy()
        automationCheckInSwitch.visibility = if (eligible) View.VISIBLE else View.GONE
        // 非 NodeLoc 或 HTTP 页直接隐藏，而非禁用，避免 UI 暗示这些页面可以执行签到。
        if (!eligible) return
        val activeTab = requireNotNull(tab)
        val pending = automationLaunchCoordinator.pendingActionForTab(activeTab.id) as? PendingAutomationAction.StartNodeLocCheckIn
        // 仅同 Tab 的 active 状态可以投影为 checked，避免跨 Tab 伪造输入焦点或控制权。
        val ownedActive = state.active && state.sourceTabId == activeTab.id
        // 待通知权限仅在没有其他 Tab 活跃签到时可撤销；全局单实例活跃态必须优先禁用当前 Switch。
        val busyElsewhere = state.active && !ownedActive
        // 首个 eligible 页面无论空闲或忙碌都完成 hydration；否则空闲首屏会吞掉之后真实的占用提示。
        val firstEligibleHydration = !checkInBusyHydrated
        checkInBusyHydrated = true
        if (busyElsewhere) {
            if (firstEligibleHydration) {
                // 已存在任务只建立观察基线，不能在用户刚打开面板时补播历史占用 Toast。
                checkInToastEvents.primeBusy(state.requestId, activeTab.id)
            } else if (checkInToastEvents.shouldShowBusy(state.requestId, activeTab.id)) {
                // 后续切换观察 Tab 或新 request 才能得到一次占用说明，避免 render 重入刷屏。
                showCheckInLongToast(getString(R.string.automation_check_in_other_tab))
            }
        }
        bindingCheckInSwitch = true
        // 程序投影时必须阻断监听器，OFF 终态自动取消勾选也不能反向调用 Coordinator.cancel。
        automationCheckInSwitch.isChecked = ownedActive || pending != null
        // 本 Tab 的 pending 仍必须可关闭；只有其他 Tab 的活跃单例才禁止当前操作。
        // 该禁用不取消 pending，用户回到来源 Tab 或任务结束后仍能看到自身请求的真实投影。
        automationCheckInSwitch.isEnabled = !busyElsewhere
        bindingCheckInSwitch = false
        // 视觉状态完全由 Switch 表达；动态文案改由长 Toast 告知，避免面板高度随阶段变化。
        automationCheckInSwitch.contentDescription = getString(R.string.automation_check_in_switch)
    }

    /** 长 Toast 文案：活动态显示阶段，终态显示结果。 */
    private fun checkInStateText(state: SiteCheckInState): String = when {
        // 活动态结果尚未稳定，必须优先阶段，不能让旧 result 抢占最新执行反馈。
        state.active -> getString(checkInMenuMessageRes(state.phase))
        state.result != null -> getString(checkInResultMessageRes(state.result))
        else -> getString(R.string.automation_check_in_switch)
    }

    /** 签到阶段反馈使用长 Toast，替代面板内的动态状态文字。 */
    private fun showCheckInLongToast(message: String) {
        // 新阶段必须替换旧 Toast，防止 WebView 回调较快时用户晚看到过期状态。
        checkInToast?.cancel()
        checkInToast = Toast.makeText(activity, message, Toast.LENGTH_LONG).also(Toast::show)
    }

    private fun checkInMenuMessageRes(phase: SiteCheckInPhase): Int = when (phase) {
        // 活动态统一沿用详情页文案，两个入口不会对同一 Coordinator 阶段作出不同解释。
        SiteCheckInPhase.PENDING_BOUNDARY -> R.string.site_check_in_status_waiting_boundary
        SiteCheckInPhase.PREPARING -> R.string.site_check_in_status_preparing
        SiteCheckInPhase.EXECUTING -> R.string.site_check_in_status_executing
        SiteCheckInPhase.VERIFYING -> R.string.site_check_in_status_verifying
        SiteCheckInPhase.OFF -> error("Active check-in cannot be OFF")
    }

    /** 签到终态结果到本地化文案的一一映射，新增结果类型时编译器会强制补齐。 */
    private fun checkInResultMessageRes(result: com.leapsea.aibrowser.domain.checkin.SiteCheckInResult): Int = when (result) {
        com.leapsea.aibrowser.domain.checkin.SiteCheckInResult.SUCCESS -> R.string.site_check_in_result_success
        com.leapsea.aibrowser.domain.checkin.SiteCheckInResult.ALREADY_CHECKED_IN -> R.string.site_check_in_result_already
        com.leapsea.aibrowser.domain.checkin.SiteCheckInResult.BUTTON_NOT_FOUND -> R.string.site_check_in_result_button_missing
        com.leapsea.aibrowser.domain.checkin.SiteCheckInResult.CONFIRMATION_UNAVAILABLE -> R.string.site_check_in_result_confirmation_unavailable
        com.leapsea.aibrowser.domain.checkin.SiteCheckInResult.SCRIPT_ERROR -> R.string.site_check_in_result_script_error
        com.leapsea.aibrowser.domain.checkin.SiteCheckInResult.LOGIN_REQUIRED -> R.string.site_check_in_result_login_required
        com.leapsea.aibrowser.domain.checkin.SiteCheckInResult.NETWORK_UNAVAILABLE -> R.string.site_check_in_result_network_unavailable
        com.leapsea.aibrowser.domain.checkin.SiteCheckInResult.HOST_UNAVAILABLE -> R.string.site_check_in_result_host_unavailable
        com.leapsea.aibrowser.domain.checkin.SiteCheckInResult.TARGET_GROUP_REMOVED -> R.string.site_check_in_result_group_removed
        com.leapsea.aibrowser.domain.checkin.SiteCheckInResult.USER_CANCELLED -> R.string.site_check_in_result_cancelled
    }

    /** 运行中的任务优先；空闲时按 NodeLoc 页面、再按 URL 与页面分类匹配结构化规则。 */
    private fun resolveAvailablePageAutomation(
        currentTabId: String?,
        ruleActive: Boolean,
        autoBrowseActive: Boolean,
    ): AvailablePageAutomation? {
        val tab = currentTabId?.let(tabManager::findTab) ?: return null
        if (autoBrowseActive) return AvailablePageAutomation.NodeLocAutoBrowse
        if (ruleActive) {
            val ruleId = coordinator.currentSession(tab.id)?.ruleId ?: return null
            return graph.automationRepository.findRule(ruleId)
                ?.let(AvailablePageAutomation::StructuredRule)
        }
        val url = tab.webView.url ?: tab.url
        if (isInternalHomeUrl(url)) return null
        if (PageAutomationRuleResolver.isNodeLocPage(url)) {
            return AvailablePageAutomation.NodeLocAutoBrowse
        }
        val intent = pageIntent(tab.id) ?: "general"
        val matchedRule = runCatching { graph.automationRepository.findMatchingRule(url, intent) }
            .getOrNull()
        return PageAutomationRuleResolver.resolve(url, matchedRule)
    }

    /** 面板标题：NodeLoc 使用内置名称，结构化规则使用用户定义的规则名。 */
    private fun automationDisplayName(automation: AvailablePageAutomation): String = when (automation) {
        AvailablePageAutomation.NodeLocAutoBrowse -> getString(R.string.automation_node_loc_rule_name)
        is AvailablePageAutomation.StructuredRule -> automation.rule.name
    }

    /** 自动化面板的操作反馈统一使用短 Toast；签到阶段反馈另走 [showCheckInLongToast]。 */
    private fun toast(message: String) {
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
    }

    /** 文案统一按宿主 Activity 的语言配置解析，保证与浏览页其他文本一致。 */
    private fun getString(resId: Int, vararg formatArgs: Any): String = activity.getString(resId, *formatArgs)

    private fun getColor(resId: Int): Int = activity.getColor(resId)

    /** 自动浏览消息文案与通知、小组件共用同一扩展，保证三处措辞一致。 */
    private fun autoBrowseMessageText(message: AutoBrowseMessage): String = activity.autoBrowseMessageText(message)

    /** 队列行布局常量以 dp 定义，运行时按当前屏幕密度换算像素。 */
    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()
}
