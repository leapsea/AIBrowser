package com.leapsea.aibrowser.ui.browser

import android.annotation.SuppressLint
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.view.isVisible
import com.leapsea.aibrowser.AppGraph
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.core.AppLogger
import com.leapsea.aibrowser.domain.moretoolbar.MoreToolbarToolDefinition
import com.leapsea.aibrowser.domain.moretoolbar.MoreToolbarToolKind
import com.leapsea.aibrowser.ui.bottomsheet.BottomSheetPanel
import com.leapsea.aibrowser.ui.downloads.DownloadManagementActivity
import com.leapsea.aibrowser.ui.moremenu.MoreMenuButton
import com.leapsea.aibrowser.ui.moremenu.MoreMenuPageIndicatorController
import com.leapsea.aibrowser.ui.moremenu.MoreMenuPagingPolicy
import com.leapsea.aibrowser.ui.moremenu.PagedHorizontalScrollView
import com.leapsea.aibrowser.ui.networkrequests.NetworkRequestActivity
import com.leapsea.aibrowser.ui.resourcesniff.ResourceSniffActivity
import com.leapsea.aibrowser.ui.search.SearchEngineManagementActivity
import com.leapsea.aibrowser.ui.tabs.TabSessionManager

/**
 * 更多菜单的唯一所有者：按用户配置渲染分页工具网格、投影当前 Tab 的书签/分享/桌面模式状态、
 * 分页指示器、浮球避让，以及各工具按钮的点击分发。
 *
 * 从 BrowserActivity 拆出后，Activity 只在返回键、Intent 入口与其他面板打开时收起本菜单；
 * 需要 Activity 预注册启动器或跨控制器协作的入口（收藏管理、当前页收藏、扫码、设置、翻译开关）
 * 经 [Actions] 回调宿主，其余入口（下载、网络请求、资源嗅探、分享、搜索引擎、新建/关闭 Tab、桌面模式）在本类内完成。
 * 所有 View 操作都在主线程执行；工具按钮每次打开菜单时按最新配置重建，不跨菜单周期缓存点击闭包。
 *
 * @param floatingBall 浏览页浮球；菜单展开后按面板实际顶边重新放置，避免遮挡工具网格。
 * @param sessionManager 返回已装配的 TabSessionManager；数据恢复等待页返回 null。
 * @param isInternalHomeUrl 判断内置首页，内置页不允许收藏或分享。
 * @param homeUrl 新建/关闭 Tab 回退到的首页地址，与地址栏首页按钮同源。
 * @param actions 需要宿主参与的菜单动作。
 */
internal class MoreMenuController(
    private val activity: ComponentActivity,
    private val graph: AppGraph,
    private val floatingBall: TextView,
    private val sessionManager: () -> TabSessionManager?,
    private val isInternalHomeUrl: (String) -> Boolean,
    private val homeUrl: () -> String,
    private val actions: Actions,
) {
    /** 需要宿主 Activity 参与的菜单动作；均在主线程回调，且调用前菜单已收起。 */
    interface Actions {
        /** 打开菜单前收起自动化面板与 Tab 面板，三个底部弹框互斥。 */
        fun hideOtherPanels()

        /** 以宿主注册的结果启动器打开收藏管理页。 */
        fun openBookmarks()

        /** 打开当前页面的收藏编辑对话框。 */
        fun editCurrentBookmark()

        /** 以宿主注册的结果启动器打开扫码页。 */
        fun openScanner()

        /** 以宿主注册的结果启动器打开设置页，并携带当前页已识别的源语种。 */
        fun openSettings()

        /** 用户切换翻译开关；投影期间的回调由翻译控制器自身屏蔽。 */
        fun onTranslationToggleChanged(enabled: Boolean)

        /** 菜单重建后把当前 Tab 的翻译状态投影到新的开关按钮。 */
        fun renderTranslationToggle()
    }

    private val moreMenuOverlay: FrameLayout = activity.findViewById(R.id.more_menu_overlay)
    // 底部弹框内容 Group 为公共组件，宿主据此统一投影边缘与透明度偏好。
    val moreMenuPanel: BottomSheetPanel = activity.findViewById(R.id.more_menu_panel)
    // 工具 ID -> 当前菜单周期内的按钮；每次渲染前清空，避免持有上一轮的按钮实例。
    private val moreToolButtons = linkedMapOf<String, MoreMenuButton>()
    private val moreMenuPages: PagedHorizontalScrollView = activity.findViewById(R.id.more_menu_pages)
    private val moreMenuPageContainer: LinearLayout = activity.findViewById(R.id.more_menu_page_container)
    private val moreMenuPageIndicatorController = MoreMenuPageIndicatorController(
        context = activity,
        footer = activity.findViewById(R.id.more_menu_page_footer),
        container = activity.findViewById(R.id.more_menu_page_indicators),
        onPageRequested = ::scrollMoreMenuToPage,
    )
    // 程序投影桌面模式开关时置位，阻止监听器把投影误当作用户切换而触发重载。
    private var bindingDesktopModeToggle = false

    // 调用方均在 TabSessionManager 装配后进入；未装配时 requireNotNull 与原 lateinit 访问同样立即失败。
    private val tabManager: TabSessionManager get() = requireNotNull(sessionManager())

    /** 菜单是否可见；返回键据此决定先收起菜单。 */
    val isVisible: Boolean
        get() = moreMenuOverlay.isVisible

    /** 当前菜单周期内的翻译开关；菜单尚未渲染或配置中未启用翻译工具时返回 null。 */
    fun translationToggle(): MoreMenuButton? = moreToolButtons[MORE_TOOL_TRANSLATION]

    /** 只在浏览器完成装配后安装监听；恢复等待页不允许打开菜单。 */
    fun bind() {
        activity.findViewById<View>(R.id.more_button).setOnClickListener { toggleMoreMenu() }
        moreMenuOverlay.setOnClickListener { hideMoreMenu() }
        moreMenuPanel.setOnClickListener { /* Keep menu open. */ }
        // 指示器跟随真实滚动位置，越过页宽中点才切换，手势与点击切页表现一致。
        moreMenuPages.setOnScrollChangeListener { _, scrollX, _, _, _ ->
            renderMoreMenuPage(
                MoreMenuPagingPolicy.nearestPage(
                    scrollX = scrollX,
                    pageWidth = moreMenuPages.width,
                    pageCount = moreMenuPageContainer.childCount,
                ),
            )
        }
    }

    /** 分享当前页 URL 与标题；内置首页不可分享。 */
    private fun shareCurrentPage() {
        val tab = tabManager.activeTab() ?: return
        val url = tab.webView.url ?: tab.url
        if (isInternalHomeUrl(url)) return toast(getString(R.string.bookmark_current_unavailable))
        activity.startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, tab.webView.title ?: tab.title)
                    putExtra(Intent.EXTRA_TEXT, url)
                },
                getString(R.string.browser_share),
            ),
        )
    }

    /** 按用户配置生成 5x2 分页；XML 只保留容器，不再定义业务按钮。 */
    private fun renderConfiguredMoreToolbar(): Boolean {
        val catalog = runCatching { graph.moreToolbarCatalogProvider.load() }.getOrElse {
            toast(getString(R.string.more_toolbar_catalog_error))
            return false
        }
        val tools = graph.moreToolbarConfigurationRepository.load(catalog).enabledTools(catalog)
        val pageSize = catalog.columns * MORE_TOOLBAR_ROWS
        // 实际弹框与设置编辑器读取同一尺寸，避免编辑结果和浏览器预览密度不一致。
        val itemHeight = activity.resources.getDimensionPixelSize(R.dimen.more_toolbar_item_height)
        moreToolButtons.clear()
        moreMenuPageContainer.removeAllViews()
        tools.chunked(pageSize).forEach { pageTools ->
            val page = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                id = View.generateViewId()
            }
            pageTools.chunked(catalog.columns).forEach { rowTools ->
                val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                rowTools.forEach { tool ->
                    val button = createMoreToolbarButton(tool)
                    moreToolButtons[tool.id] = button
                    row.addView(button, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
                }
                repeat(catalog.columns - rowTools.size) {
                    row.addView(Space(activity), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
                }
                page.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, itemHeight))
            }
            repeat(MORE_TOOLBAR_ROWS - ((pageTools.size + catalog.columns - 1) / catalog.columns)) {
                page.addView(Space(activity), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, itemHeight))
            }
            moreMenuPageContainer.addView(
                page,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        moreMenuPageIndicatorController.rebuild(moreMenuPageContainer.childCount)
        return true
    }

    /** 按目录定义创建按钮：开关类工具投影状态，普通工具点击后统一走 [performMoreToolbarAction]。 */
    private fun createMoreToolbarButton(tool: MoreToolbarToolDefinition): MoreMenuButton =
        MoreMenuButton(activity).apply {
            id = resourceId(tool.viewIdResourceName, "id")
            setText(resourceId(tool.labelResourceName, "string"))
            setIcon(activity.getDrawable(resourceId(tool.iconResourceName, "drawable")))
            setCheckable(tool.kind == MoreToolbarToolKind.TOGGLE)
            setBackgroundResource(R.drawable.bg_more_menu_button)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            when (tool.id) {
                MORE_TOOL_DESKTOP_MODE -> setOnCheckedChangeListener { _, checked ->
                    if (!bindingDesktopModeToggle) {
                        tabManager.activeTabId?.let { tabManager.setDesktopMode(it, checked) }
                    }
                }
                // 投影期间的回调由翻译控制器自身的绑定标志屏蔽。
                MORE_TOOL_TRANSLATION -> setOnCheckedChangeListener { _, checked ->
                    actions.onTranslationToggleChanged(checked)
                }
                else -> setOnClickListener { performMoreToolbarAction(tool.id) }
            }
        }

    /** 普通工具的点击分发；未知工具 ID 只记录日志，兼容目录新增但代码未适配的版本。 */
    private fun performMoreToolbarAction(toolId: String) {
        when (toolId) {
            "bookmarks" -> {
                hideMoreMenu()
                actions.openBookmarks()
            }
            "current_bookmark" -> {
                hideMoreMenu()
                actions.editCurrentBookmark()
            }
            "downloads" -> {
                hideMoreMenu()
                activity.startActivity(Intent(activity, DownloadManagementActivity::class.java))
            }
            "network_requests" -> {
                val tabId = tabManager.activeTabId ?: return
                hideMoreMenu()
                activity.startActivity(
                    Intent(activity, NetworkRequestActivity::class.java)
                        .putExtra(NetworkRequestActivity.EXTRA_TAB_ID, tabId)
                )
            }
            "resource_sniff" -> {
                // 嗅探只作用于进入时的 Tab，因此必须携带当前 Tab ID。
                val tabId = tabManager.activeTabId ?: return
                hideMoreMenu()
                activity.startActivity(
                    Intent(activity, ResourceSniffActivity::class.java)
                        .putExtra(ResourceSniffActivity.EXTRA_TAB_ID, tabId)
                )
            }
            "scan" -> {
                hideMoreMenu()
                actions.openScanner()
            }
            "share" -> {
                hideMoreMenu()
                shareCurrentPage()
            }
            "settings" -> {
                hideMoreMenu()
                actions.openSettings()
            }
            "new_tab" -> {
                hideMoreMenu()
                runCatching { createTabAtConfiguredHome() }
                    .onFailure { toast(getString(R.string.tab_limit_reached, MAX_TABS)) }
            }
            "close_tab" -> {
                hideMoreMenu()
                tabManager.activeTab()?.let { tab -> tabManager.closeTab(tab.id, homeUrl()) }
            }
            "search_engines" -> {
                hideMoreMenu()
                activity.startActivity(Intent(activity, SearchEngineManagementActivity::class.java))
            }
            else -> AppLogger.info("Ignoring unknown more-toolbar action: $toolId")
        }
    }

    @SuppressLint("DiscouragedApi") // 工具的资源名来自可版本化的 raw JSON 目录。
    private fun resourceId(name: String, type: String): Int =
        activity.resources.getIdentifier(name, type, activity.packageName)

    /** 底部工具栏“更多”按钮在打开与收起之间切换。 */
    private fun toggleMoreMenu() {
        if (moreMenuOverlay.isVisible) hideMoreMenu() else showMoreMenu()
    }

    /** 每次打开都按最新配置重建工具网格，并投影当前 Tab 的收藏、分享、桌面模式与翻译状态。 */
    private fun showMoreMenu() {
        actions.hideOtherPanels()
        if (!renderConfiguredMoreToolbar()) return
        val tab = tabManager.activeTab()
        val url = tab?.webView?.url ?: tab?.url
        val canBookmark = !url.isNullOrBlank() && !isInternalHomeUrl(url)
        val moreCurrentBookmarkButton = moreToolButtons["current_bookmark"]
        moreCurrentBookmarkButton?.isEnabled = canBookmark
        moreCurrentBookmarkButton?.alpha = if (canBookmark) 1f else 0.38f
        moreToolButtons["share"]?.apply {
            isEnabled = canBookmark
            alpha = if (canBookmark) 1f else 0.38f
        }
        val isBookmarked = canBookmark && runCatching {
            graph.bookmarkRepository.findByUrl(requireNotNull(url)) != null
        }.getOrDefault(false)
        moreCurrentBookmarkButton?.setText(
            if (isBookmarked) {
                R.string.bookmark_current_edit_action
            } else {
                R.string.bookmark_current_action
            },
        )
        // ToggleButton 的 checked 状态是当前 Tab 模式的纯投影，绑定时不得触发重载。
        bindingDesktopModeToggle = true
        moreToolButtons[MORE_TOOL_DESKTOP_MODE]?.isChecked = tab?.desktopMode == true
        bindingDesktopModeToggle = false
        // 翻译开关同样只投影当前 Tab；切换 Tab 不会复制另一个 Tab 的开启状态。
        actions.renderTranslationToggle()
        moreMenuOverlay.visibility = View.VISIBLE
        // 弹框在 GONE 状态下没有可靠坐标；完成本轮测量后再按实际顶边精确避让。
        moreMenuPanel.post {
            if (moreMenuOverlay.isVisible) positionFloatingBallAboveMoreMenu()
        }
        // 首次展开直接归零，之后的点击和手势切页则统一使用水平动画。
        moreMenuPages.post {
            moreMenuPages.moveToPage(0, animated = false)
            renderMoreMenuPage(0)
        }
    }

    /** 分页滚动只影响工具网格，合并后的紧凑页脚保持固定位置。 */
    private fun scrollMoreMenuToPage(page: Int) {
        // 指示器不预先切换；真实 scrollX 在动画中跨过中点后再由 listener 更新。
        moreMenuPages.moveToPage(page, animated = true)
    }

    /** 只更新分页指示器的选中项。 */
    private fun renderMoreMenuPage(page: Int) {
        moreMenuPageIndicatorController.select(page)
    }

    /** 只隐藏菜单，不重置分页位置；下次打开时由 showMoreMenu 归零。 */
    fun hideMoreMenu() {
        moreMenuOverlay.visibility = View.GONE
    }

    /**
     * 使用窗口坐标换算 panel 在浮球父容器内的真实顶边，不假设搜索引擎栏是否显示。
     * 只校正纵向位置，用户拖动后选择的横向位置保持不变。
     */
    private fun positionFloatingBallAboveMoreMenu() {
        val container = floatingBall.parent as? ViewGroup ?: return
        if (moreMenuPanel.height <= 0 || floatingBall.height <= 0) return
        val containerLocation = IntArray(2)
        val panelLocation = IntArray(2)
        container.getLocationInWindow(containerLocation)
        moreMenuPanel.getLocationInWindow(panelLocation)
        val panelTop = (panelLocation[1] - containerLocation[1]).toFloat()
        floatingBall.y = FloatingBallPlacementPolicy.topAbovePanel(
            panelTop = panelTop,
            ballHeight = floatingBall.height,
            gap = activity.resources.getDimensionPixelSize(R.dimen.floating_ball_more_menu_gap),
            containerHeight = container.height,
        )
    }

    /** 从菜单新建 Tab 落在当前分组，地址取用户配置的首页。 */
    private fun createTabAtConfiguredHome() {
        tabManager.createTab(homeUrl())
    }

    /** 菜单内的操作反馈统一使用短 Toast，与浏览页其他入口保持一致。 */
    private fun toast(message: String) {
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
    }

    /** 文案统一按宿主 Activity 的语言配置解析，保证与浏览页其他文本一致。 */
    private fun getString(resId: Int, vararg formatArgs: Any): String = activity.getString(resId, *formatArgs)

    /** 按钮内边距以 dp 定义，运行时按当前屏幕密度换算像素。 */
    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()

    private companion object {
        // 每页固定两行，列数来自工具目录配置；设置页预览使用同一常量。
        const val MORE_TOOLBAR_ROWS = 2
        const val MORE_TOOL_DESKTOP_MODE = "desktop_mode"
        const val MORE_TOOL_TRANSLATION = "translation"
        // 与 TabSessionManager 同源，提示文案中的数字不会与实际上限不一致。
        const val MAX_TABS = TabSessionManager.DEFAULT_MAX_TABS
    }
}
