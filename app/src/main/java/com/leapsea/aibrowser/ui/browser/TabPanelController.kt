package com.leapsea.aibrowser.ui.browser

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipDescription
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.DragEvent
import android.view.View
import android.view.ViewParent
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import com.leapsea.aibrowser.AppGraph
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.domain.bookmarks.BookmarkIconPolicy
import com.leapsea.aibrowser.domain.tabs.TabDropPositionPolicy
import com.leapsea.aibrowser.domain.tabs.TabGroupMovePolicy
import com.leapsea.aibrowser.ui.automation.AutomationMenuStateProjector
import com.leapsea.aibrowser.ui.bottomsheet.BottomSheetPanel
import com.leapsea.aibrowser.ui.tabs.BrowserTabGroupSession
import com.leapsea.aibrowser.ui.tabs.BrowserTabSession
import com.leapsea.aibrowser.ui.tabs.TabDropIndicatorView
import com.leapsea.aibrowser.ui.tabs.TabSessionManager

/**
 * Tab 面板的唯一所有者：Tab 数量摘要、分组列表渲染、行增量重绑、拖拽落点反馈、
 * 跨分组移动确认与分组重命名。
 *
 * 从 BrowserActivity 拆出后，Activity 只在 Tab 集合变化、自动化状态变化、返回键与生命周期节点调用本类；
 * TabSessionManager 仍由 Activity 创建，这里通过 [sessionManager] 按需读取，未装配时（数据恢复等待页）一律视为空操作。
 * 所有 View 操作都在主线程执行；行缓存不跨越 Activity 生命周期，销毁或清空历史时由宿主调用 [clearRowCache]。
 *
 * @param sessionManager 返回已装配的 TabSessionManager；数据恢复等待页返回 null。
 * @param themeColor 解析当前主题色属性，保证面板与 Activity 使用同一套调色板。
 * @param isInternalPage 判断内置首页，内置页在列表中显示固定标题而非 URL。
 * @param configuredHomeUrl 新建/关闭 Tab 回退到的首页地址，与地址栏首页按钮同源。
 * @param capturedFavicon 按 tabId 读取内存中的网页图标，列表渲染不触发网络抓取。
 * @param hideOtherPanels 打开面板前收起更多菜单与自动化面板，三个底部弹框互斥。
 * @param hideFloatingBall 面板可见期间隐藏浮球，避免浮球遮挡列表底部操作。
 * @param onHidden 面板收起后由宿主按当前页面重新投影浮球。
 */
internal class TabPanelController(
    private val activity: ComponentActivity,
    private val graph: AppGraph,
    private val sessionManager: () -> TabSessionManager?,
    private val themeColor: (Int) -> Int,
    private val isInternalPage: (String) -> Boolean,
    private val configuredHomeUrl: () -> String,
    private val capturedFavicon: (String) -> BrowserActivity.CapturedFavicon?,
    private val hideOtherPanels: () -> Unit,
    private val hideFloatingBall: () -> Unit,
    private val onHidden: () -> Unit,
) {
    private val tabsButton: Button = activity.findViewById(R.id.tabs_button)
    private val tabListOverlay: FrameLayout = activity.findViewById(R.id.tab_list_overlay)
    // 底部弹框内容 Group 为公共组件，宿主据此统一投影边缘与透明度偏好。
    val tabListPanel: BottomSheetPanel = activity.findViewById(R.id.tab_list_panel)
    private val tabListScroll: ScrollView = activity.findViewById(R.id.tab_list_scroll)
    private val tabListContainer: LinearLayout = activity.findViewById(R.id.tab_list_container)
    // 上一次整表渲染的结构签名；签名不变时只重绑行显示，不重建 View。
    private var tabListStructure: List<String>? = null
    // tabId -> 行 View 的稳定索引，仅在结构签名变化时整体失效。
    private val tabListRows = linkedMapOf<String, View>()
    private val tabListRowBinder by lazy {
        TabListRowBinder(activity, { themeColor(R.attr.appPrimaryColor) }, ::tabRowBackground, ::displayTabLocation, ::bindTabListIcon)
    }
    // 同一时刻只允许一个落点处于展开态，切换落点时先收起旧的。
    private var activeTabDropIndicator: TabDropIndicatorView? = null
    // EXITED 事件的延迟收起任务；进入相邻落点时取消，避免指示器闪烁。
    private var pendingTabDropIndicatorClear: Runnable? = null
    // 最近一次投影的自动化 Tab 集合，用于跳过无变化的整表重绘。
    private var automationBadgeTabIds: Set<String> = emptySet()

    /** 面板可见性同时决定浮球是否隐藏与返回键是否先收起面板。 */
    val isVisible: Boolean
        get() = tabListOverlay.isVisible

    /** 只在浏览器完成装配后安装点击监听；恢复等待页不允许打开面板。 */
    fun bind() {
        // 顶栏 Tab 数按钮打开面板，点击遮罩区域收起面板。
        tabsButton.setOnClickListener { show() }
        tabListOverlay.setOnClickListener { hide() }
        activity.findViewById<View>(R.id.tab_list_new_group_button).apply {
            isEnabled = graph.webViewProfileManager.isSupported
            alpha = if (isEnabled) 1f else 0.35f
            setOnClickListener {
                // 设备不支持 Profile 隔离时分组没有意义，按钮保持半透明并只给出提示。
                if (!graph.webViewProfileManager.isSupported) {
                    toast(activity.getString(R.string.tab_group_isolation_unavailable))
                    return@setOnClickListener
                }
                runCatching { createGroupAtConfiguredHome() }
                    .onSuccess { hide() }
                    .onFailure { toast(activity.getString(R.string.tab_limit_reached, MAX_TABS)) }
            }
        }
    }

    /** 顶栏只展示紧凑数量，完整数量写入无障碍描述。 */
    fun renderTabSummary(tabs: List<BrowserTabSession>) {
        tabsButton.text = activity.getString(R.string.tab_count_compact, tabs.size)
        tabsButton.contentDescription = activity.getString(R.string.tab_list_description, tabs.size)
    }

    /** Tab 集合变化总会刷新摘要；仅在面板可见时才重绘列表，后台变化不构建 View。 */
    fun onTabsChanged(tabs: List<BrowserTabSession>) {
        renderTabSummary(tabs)
        if (tabListOverlay.isVisible) {
            renderTabList(tabs)
            hideFloatingBall()
        }
    }

    /** 打开面板：先收起其他底部弹框与浮球，再按最新会话整表渲染。 */
    fun show() {
        val tabManager = sessionManager() ?: return
        hideOtherPanels()
        hideFloatingBall()
        renderTabList(tabManager.allTabs())
        tabListOverlay.visibility = View.VISIBLE
    }

    /**
     * 收起面板时立即复位落点指示器，并清理用户在面板中留下的空分组。
     * 空分组只在面板关闭时清理，避免拖动过程中分组头突然消失打断落点计算。
     */
    fun hide() {
        clearTabDropIndicator(animate = false)
        tabListOverlay.visibility = View.GONE
        sessionManager()?.discardEmptyGroups()
        onHidden()
    }

    /** 自动化徽标集合未变化时不重绘；面板不可见时只记录最新集合。 */
    fun refreshAutomationBadges(next: Set<String>) {
        if (next == automationBadgeTabIds) return
        automationBadgeTabIds = next
        val tabManager = sessionManager() ?: return
        if (tabListOverlay.isVisible) {
            renderTabList(tabManager.allTabs())
        }
    }

    /** 行缓存不可跨越 Activity 生命周期，防止保留主题 Context 和旧点击闭包。 */
    fun clearRowCache() {
        tabListRows.clear()
    }

    /**
     * 按“分组卡片 → 落点 → 行 → 落点”的顺序构建列表，每个可视边界都有独立落点。
     * 结构未变时走增量重绑分支，保留拖动中的 View 身份；结构变化时整表重建并重新计算高度与滚动位置。
     */
    private fun renderTabList(tabs: List<BrowserTabSession>) {
        val tabManager = sessionManager() ?: return
        val groups = tabManager.allGroups()
        // 结构签名不含 URL/标题/徽标；这些频繁变化只重绑显示，保留正在拖动的落点 View。
        // 分组名称、成员顺序与选中项会影响结构/组头绑定，因此仍使整表失效。
        val structure = groups.flatMap { listOf(it.id, it.name) } +
            tabs.flatMap { listOf(it.id, it.groupId) } + listOf(tabManager.activeTabId.orEmpty())
        // 自动化概览仍从同一投影器获取，增量绑定不维护第二份任务状态。
        var activeTabView: View? = null
        val activeAutomationTabs = AutomationMenuStateProjector.projectOverview(
            currentTabId = tabManager.activeTabId,
            sessions = graph.sessionCoordinator.activeSessions(),
            autoBrowseState = graph.autoBrowseCoordinator.currentState(),
            checkInState = graph.siteCheckInCoordinator.currentState(),
        ).activeTabIds
        // 仅可见且结构完全一致时复用；重新打开面板仍执行原有高度和滚动定位。
        if (tabListOverlay.isVisible && tabListStructure == structure && tabListRows.size == tabs.size) {
            // 重绑不替换点击、长按和落点监听器，拖动中的平台身份保持不变。
            tabs.forEach { tab ->
                tabListRows[tab.id]?.let { tabListRowBinder.bind(it, tab, tab.id == tabManager.activeTabId, tab.id in activeAutomationTabs) }
            }
            return
        }
        clearTabDropIndicator(animate = false)
        tabListContainer.removeAllViews()
        // 结构变更才销毁旧行引用，避免缓存引用到关闭页或其他 Profile 的显示数据。
        tabListRows.clear()
        tabListStructure = structure
        val layoutInflater = activity.layoutInflater
        // Sheet 内边距 6dp 与分组自身边距 2dp 组合为实际 8dp 外缘；分组间仅额外保留 6dp。
        groups.forEachIndexed { groupIndex, group ->
            // 分组卡片以 groupId 作为 tag，便于无障碍与调试工具定位。
            val groupItem = layoutInflater.inflate(R.layout.item_tab_group, tabListContainer, false)
            groupItem.tag = group.id
            groupItem.clipToOutline = true
            val groupTabs = tabManager.tabsInGroup(group.id)
            val groupTitle = groupItem.findViewById<TextView>(R.id.tab_group_title)
            val groupCount = groupItem.findViewById<TextView>(R.id.tab_group_count)
            val groupHeader = groupItem.findViewById<View>(R.id.tab_group_header)
            val groupTabContainer = groupItem.findViewById<LinearLayout>(R.id.tab_group_tabs)
            // 含当前 Tab 的分组使用主题色与粗体标题，帮助用户快速定位所在分组。
            val containsActiveTab = groupTabs.any { it.id == tabManager.activeTabId }
            groupTitle.apply {
                text = group.name
                setTextColor(
                    if (containsActiveTab) themeColor(R.attr.appPrimaryColor)
                    else activity.getColor(R.color.text_primary)
                )
                setTypeface(typeface, if (containsActiveTab) Typeface.BOLD else Typeface.NORMAL)
            }
            groupCount.text = activity.getString(R.string.tab_group_count_compact, groupTabs.size)
            groupCount.setTextColor(
                if (containsActiveTab) themeColor(R.attr.appPrimaryColor) else activity.getColor(R.color.text_secondary)
            )
            groupCount.setBackgroundResource(
                if (containsActiveTab) R.drawable.bg_tab_group_count else R.drawable.bg_tab_group_count_neutral
            )
            groupHeader.contentDescription = activity.getString(
                R.string.tab_group_header_description,
                group.name,
                groupTabs.size,
                if (containsActiveTab) activity.getString(R.string.tab_group_current_suffix) else "",
            )
            groupItem.findViewById<ImageButton>(R.id.tab_group_new_tab).apply {
                contentDescription = activity.getString(R.string.tab_group_new_tab_description, group.name)
                setOnClickListener {
                    runCatching { createTabAtConfiguredHome(group.id) }
                        .onSuccess { hide() }
                        .onFailure { toast(activity.getString(R.string.tab_limit_reached, MAX_TABS)) }
                }
            }
            groupItem.findViewById<ImageButton>(R.id.tab_group_rename).apply {
                contentDescription = activity.getString(R.string.tab_group_rename_description, group.name)
                setOnClickListener { showRenameTabGroupDialog(group) }
            }
            // 每组首个落点对应插入位置 0；后续落点在循环中逐行追加并串联。
            var precedingDropIndicator = createTabDropIndicator(group.id, 0)
            groupTabContainer.addView(
                precedingDropIndicator,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
            if (groupTabs.isNotEmpty()) {
                groupTabs.forEachIndexed { index, tab ->
                    val selected = tab.id == tabManager.activeTabId
                    val item = layoutInflater.inflate(R.layout.item_tab_switcher, groupTabContainer, false)
                    if (selected) activeTabView = item
                    // 稳定 Tab ID 只索引 View；显示绑定从当前会话重新读取标题和图标。
                    tabListRows[tab.id] = item
                    tabListRowBinder.bind(item, tab, selected, tab.id in activeAutomationTabs)
                    val close = item.findViewById<ImageButton>(R.id.tab_item_close)
                    item.setOnClickListener {
                        tabManager.selectTab(tab.id)
                        hide()
                    }
                    // 长按开始系统拖放；localState 只携带 tabId，落点据此识别合法拖动。
                    item.setOnLongClickListener { source ->
                        val clip = ClipData.newPlainText(TAB_DRAG_LABEL, tab.id)
                        source.startDragAndDrop(clip, View.DragShadowBuilder(source), tab.id, 0)
                    }
                    val followingDropIndicator = createTabDropIndicator(
                        targetGroupId = group.id,
                        targetBoundaryIndex = index + 1,
                    )
                    bindTabRowDropTarget(
                        item = item,
                        targetGroupId = group.id,
                        before = precedingDropIndicator,
                        beforeBoundaryIndex = index,
                        after = followingDropIndicator,
                        afterBoundaryIndex = index + 1,
                    )
                    // 关闭最后一个 Tab 时由 TabSessionManager 以首页地址补建，列表不会变为空。
                    close.setOnClickListener { tabManager.closeTab(tab.id, configuredHomeUrl()) }
                    groupTabContainer.addView(
                        item,
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            dp(TAB_ROW_LAYOUT_HEIGHT_DP),
                        ).apply {
                            setMargins(dp(6), 0, dp(6), 0)
                        },
                    )
                    groupTabContainer.addView(
                        followingDropIndicator,
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ),
                    )
                    precedingDropIndicator = followingDropIndicator
                }
            }
            // 拖到分组标题仍保持原有“移动到组末尾”语义，并复用同一个末尾落点反馈。
            bindTabDropTarget(groupHeader, group.id, precedingDropIndicator) { groupTabs.size }
            tabListContainer.addView(
                groupItem,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    setMargins(dp(2), if (groupIndex == 0) dp(2) else dp(6), dp(2), 0)
                },
            )
        }
        // 滚动区高度由布局决定（wrap_content + 权重），不在代码中计算。

        // 打开面板时把当前 Tab 滚动到可视区顶部附近；行已被移除时放弃定位。
        activeTabView?.let { target ->
            tabListScroll.post {
                if (target.isAttachedToWindow && target.isDescendantOf(tabListContainer)) {
                    runCatching {
                        val rect = android.graphics.Rect()
                        target.getDrawingRect(rect)
                        tabListContainer.offsetDescendantRectToMyCoords(target, rect)
                        tabListScroll.smoothScrollTo(0, rect.top - dp(6))
                    }
                }
            }
        }
    }

    /** 异步滚动前确认行仍挂在当前列表下，避免对已被整表重建移除的 View 计算坐标。 */
    private fun View.isDescendantOf(root: View): Boolean {
        var current: ViewParent? = parent
        while (current != null) {
            if (current === root) return true
            if (current !is View) return false
            current = current.parent
        }
        return false
    }

    /** 选中行使用半透明主题容器色，未选中保持透明以透出分组卡片背景。 */
    private fun tabRowBackground(selected: Boolean): GradientDrawable = GradientDrawable().apply {
        setColor(
            if (selected) ColorUtils.setAlphaComponent(themeColor(R.attr.appPrimaryContainerColor), 130)
            else Color.TRANSPARENT
        )
        cornerRadius = dp(10).toFloat()
    }

    /** 行副标题只显示主机名；休眠 Tab 读取持久化 URL，不为显示创建 WebView。 */
    private fun displayTabLocation(tab: BrowserTabSession): String {
        val rawUrl = tab.webViewOrNull?.url ?: tab.url
        if (isInternalPage(rawUrl)) return activity.getString(R.string.internal_home_title)
        val uri = runCatching { Uri.parse(rawUrl) }.getOrNull()
        return uri?.host?.removePrefix("www.")?.ifBlank { rawUrl }.orEmpty().ifBlank { rawUrl }
    }

    /**
     * 每个可视边界对应一个独立落点，目标索引在创建时固定。
     * 重绘列表会重建全部落点，因此监听器不会持有过期的分组顺序。
     */
    private fun createTabDropIndicator(
        targetGroupId: String,
        targetBoundaryIndex: Int,
    ): TabDropIndicatorView = TabDropIndicatorView(
        context = activity,
        indicatorColor = themeColor(R.attr.appPrimaryColor),
    ).also { indicator ->
        bindTabDropTarget(indicator, targetGroupId, indicator) { targetBoundaryIndex }
    }

    /**
     * item 上下半区扩大了边界命中范围，用户不必精确拖到 2dp 的静止间隙。
     * LOCATION 只更新预览，DROP 才提交排序，取消拖动不会改变仓储顺序。
     */
    private fun bindTabRowDropTarget(
        item: View,
        targetGroupId: String,
        before: TabDropIndicatorView,
        beforeBoundaryIndex: Int,
        after: TabDropIndicatorView,
        afterBoundaryIndex: Int,
    ) {
        item.setOnDragListener { target, event ->
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> isTabDragStarted(event)
                DragEvent.ACTION_DRAG_LOCATION -> {
                    if (event.localState !is String) return@setOnDragListener false
                    val useBefore = event.y < target.height / 2f
                    activateTabDropIndicator(if (useBefore) before else after)
                    true
                }
                DragEvent.ACTION_DRAG_EXITED -> {
                    scheduleTabDropIndicatorClear()
                    true
                }
                DragEvent.ACTION_DROP -> {
                    val tabId = event.localState as? String ?: return@setOnDragListener false
                    val useBefore = event.y < target.height / 2f
                    clearTabDropIndicator()
                    requestTabMove(
                        tabId,
                        targetGroupId,
                        if (useBefore) beforeBoundaryIndex else afterBoundaryIndex,
                    )
                    true
                }
                DragEvent.ACTION_DRAG_ENDED -> {
                    clearTabDropIndicator()
                    true
                }
                else -> event.localState is String
            }
        }
    }

    /**
     * 行间 View 和分组标题共用此监听器；二者都对应唯一、无方向歧义的边界。
     * EXITED 延迟收起可跨越 View 事件交界，避免指示器在相邻目标间闪烁。
     */
    private fun bindTabDropTarget(
        view: View,
        targetGroupId: String,
        indicator: TabDropIndicatorView,
        targetBoundaryIndex: () -> Int,
    ) {
        view.setOnDragListener { _, event ->
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> isTabDragStarted(event)
                DragEvent.ACTION_DRAG_ENTERED,
                DragEvent.ACTION_DRAG_LOCATION,
                -> {
                    if (event.localState !is String) return@setOnDragListener false
                    activateTabDropIndicator(indicator)
                    true
                }
                DragEvent.ACTION_DRAG_EXITED -> {
                    scheduleTabDropIndicatorClear()
                    true
                }
                DragEvent.ACTION_DROP -> {
                    val tabId = event.localState as? String ?: return@setOnDragListener false
                    clearTabDropIndicator()
                    requestTabMove(tabId, targetGroupId, targetBoundaryIndex())
                    true
                }
                DragEvent.ACTION_DRAG_ENDED -> {
                    clearTabDropIndicator()
                    true
                }
                else -> event.localState is String
            }
        }
    }

    /** 只接受本面板发起、携带纯文本 tabId 的拖动，外部应用拖入的内容一律忽略。 */
    private fun isTabDragStarted(event: DragEvent): Boolean =
        event.localState is String &&
            event.clipDescription?.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) == true

    /** 展开目标落点并收起上一个，保证任意时刻最多一个落点高亮。 */
    private fun activateTabDropIndicator(indicator: TabDropIndicatorView) {
        cancelPendingTabDropIndicatorClear()
        if (activeTabDropIndicator === indicator) return
        activeTabDropIndicator?.setDropPositionActive(false)
        activeTabDropIndicator = indicator
        indicator.setDropPositionActive(true)
    }

    /** EXITED 后延迟收起；若随即进入相邻目标，activate 会取消这次收起。 */
    private fun scheduleTabDropIndicatorClear() {
        cancelPendingTabDropIndicatorClear()
        val clear = Runnable {
            pendingTabDropIndicatorClear = null
            clearTabDropIndicator()
        }
        pendingTabDropIndicatorClear = clear
        tabListContainer.postDelayed(clear, TAB_DROP_EXIT_CLEAR_DELAY_MS)
    }

    private fun cancelPendingTabDropIndicatorClear() {
        pendingTabDropIndicatorClear?.let(tabListContainer::removeCallbacks)
        pendingTabDropIndicatorClear = null
    }

    /** DROP、ENDED 与整表重建都会走这里；重建时关闭动画，避免对即将移除的 View 播放过渡。 */
    private fun clearTabDropIndicator(animate: Boolean = true) {
        cancelPendingTabDropIndicatorClear()
        activeTabDropIndicator?.setDropPositionActive(false, animate)
        activeTabDropIndicator = null
    }

    /**
     * 同组移动直接提交；跨组移动意味着切换 Cookie/存储 Profile，需按用户偏好弹出确认。
     * 落点边界索引先经 TabDropPositionPolicy 换算为插入索引，抵消源行自身移除带来的偏移。
     */
    private fun requestTabMove(tabId: String, targetGroupId: String, targetBoundaryIndex: Int) {
        val tabManager = sessionManager() ?: return
        val source = tabManager.findTab(tabId) ?: return
        val sourceIndex = tabManager.tabsInGroup(source.groupId).indexOfFirst { it.id == tabId }
        if (sourceIndex < 0) return
        val targetIndex = TabDropPositionPolicy.insertionIndex(
            sourceGroupId = source.groupId,
            targetGroupId = targetGroupId,
            sourceIndex = sourceIndex,
            targetBoundaryIndex = targetBoundaryIndex,
        )
        if (source.groupId == targetGroupId) {
            tabManager.moveTab(tabId, targetGroupId, targetIndex)
            return
        }
        if (!graph.webViewProfileManager.isSupported) {
            toast(activity.getString(R.string.tab_group_isolation_unavailable))
            return
        }
        // 目标分组可能已在拖动期间被清理，找不到时直接放弃本次移动。
        val targetGroup = tabManager.findGroup(targetGroupId) ?: return
        val warningEnabled = graph.tabMoveWarningSettingsRepository.shouldShowWarning()
        if (!TabGroupMovePolicy.requiresWarning(source.groupId, targetGroupId, warningEnabled)) {
            performCrossGroupTabMove(tabId, targetGroupId, targetIndex)
            return
        }
        // “不再提示”只在用户确认移动时落盘，取消对话框不改变偏好。
        val doNotShowAgain = CheckBox(activity).apply {
            text = activity.getString(R.string.tab_group_move_do_not_show_again)
            setPadding(dp(20), 0, dp(20), 0)
        }
        AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.tab_group_move_title, targetGroup.name))
            .setMessage(R.string.tab_group_move_message)
            .setView(doNotShowAgain)
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.tab_group_move_confirm) { _, _ ->
                if (doNotShowAgain.isChecked) {
                    runCatching { graph.tabMoveWarningSettingsRepository.suppressFutureWarnings() }
                }
                performCrossGroupTabMove(tabId, targetGroupId, targetIndex)
            }
            .show()
    }

    /** 跨组移动会重建 WebView 并绑定新 Profile；失败只提示，不留下半移动状态。 */
    private fun performCrossGroupTabMove(tabId: String, targetGroupId: String, targetIndex: Int) {
        val tabManager = sessionManager() ?: return
        runCatching { tabManager.moveTab(tabId, targetGroupId, targetIndex) }
            .onFailure { toast(activity.getString(R.string.tab_group_isolation_unavailable)) }
    }

    /** 名称校验由 TabSessionManager 负责；非法名称保持对话框打开并在输入框上标错。 */
    private fun showRenameTabGroupDialog(group: BrowserTabGroupSession) {
        val input = EditText(activity).apply {
            hint = activity.getString(R.string.tab_group_name_hint)
            setText(group.name)
            setSelection(text.length)
            maxLines = 1
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.tab_group_rename_title)
            .setView(input)
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.dialog_save, null)
            .create()
        dialog.show()
        // 覆盖确认按钮的默认关闭行为，校验失败时对话框保持打开供用户修改。
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val tabManager = sessionManager() ?: return@setOnClickListener
            runCatching { tabManager.renameGroup(group.id, input.text.toString()) }
                .onSuccess { dialog.dismiss() }
                .onFailure { input.error = activity.getString(R.string.tab_group_name_invalid) }
        }
    }

    /** 只有与当前页面同站点的已捕获图标才可显示，否则回退通用地球图标。 */
    private fun bindTabListIcon(icon: ImageView, tab: BrowserTabSession) {
        // 休眠 Tab 只有持久化 URL，渲染列表不得为获取图标而初始化 WebView。
        val url = tab.webViewOrNull?.url ?: tab.url
        val captured = capturedFavicon(tab.id)
        val bitmap = captured
            ?.takeIf { BookmarkIconPolicy.isSameSite(it.pageUrl, url) }
            ?.png
            ?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        if (bitmap != null) {
            icon.clearColorFilter()
            icon.setImageBitmap(bitmap)
        } else {
            icon.setImageResource(R.drawable.ic_globe)
            icon.setColorFilter(activity.getColor(R.color.text_primary))
        }
    }

    /** 从分组 Header 创建时必须显式指定目标组，不能依赖当前激活分组。 */
    private fun createTabAtConfiguredHome(groupId: String) {
        sessionManager()?.createTabInGroup(groupId, configuredHomeUrl())
    }

    /** 新分组和首个 Tab 作为同一个用户操作，Tab 上限校验必须先于分组持久化。 */
    private fun createGroupAtConfiguredHome() {
        sessionManager()?.createTabInNewGroup(configuredHomeUrl())
    }

    /** 面板内的操作反馈统一使用短 Toast，与 Activity 其他入口保持一致。 */
    private fun toast(message: String) {
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
    }

    /** 布局常量以 dp 定义，运行时按当前屏幕密度换算像素。 */
    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()

    private companion object {
        // 上限与 TabSessionManager 同源，提示文案中的数字不会与实际限制不一致。
        const val MAX_TABS = TabSessionManager.DEFAULT_MAX_TABS
        // 行布局高度 40dp。
        const val TAB_ROW_LAYOUT_HEIGHT_DP = 40
        const val TAB_DRAG_LABEL = "aibrowser-tab"
        // 约三帧的收起延迟，足以跨越相邻 View 之间的 EXITED/ENTERED 事件间隙。
        const val TAB_DROP_EXIT_CLEAR_DELAY_MS = 48L
    }
}
