package com.leapsea.aibrowser.ui.tabs

import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import com.leapsea.aibrowser.automation.WebAutomationEngine
import com.leapsea.aibrowser.domain.tabs.BrowserTabGroupRecord
import com.leapsea.aibrowser.domain.tabs.BrowserTabPageMetadata
import com.leapsea.aibrowser.domain.tabs.BrowserTabRecord
import com.leapsea.aibrowser.domain.tabs.BrowserTabRepository
import com.leapsea.aibrowser.domain.tabs.TabOrderPlanner
import com.leapsea.aibrowser.domain.tabs.TabWebViewPoolEntry
import com.leapsea.aibrowser.domain.tabs.TabWebViewPoolPolicy
import java.util.UUID

data class BrowserTabSession(
    val id: String,
    val automationEngine: WebAutomationEngine,
    var groupId: String,
    var url: String,
    var title: String,
    var position: Int,
    var desktopMode: Boolean,
) {
    var webViewOrNull: WebView? = null
        internal set
    internal var lastAccessOrder: Long = 0L
    // 记录是否已对当前实例调用 onPause，避免重复调用；实例释放后随之重置。
    internal var webViewPaused: Boolean = false

    /** 调用方只能在当前 Tab 或已固定自动化 Tab 上使用该入口。 */
    val webView: WebView
        get() = checkNotNull(webViewOrNull) { "TAB_WEB_VIEW_NOT_INITIALIZED:$id" }
}

data class BrowserTabGroupSession(
    val id: String,
    var name: String,
    var position: Int,
)

class TabLimitReachedException(limit: Int) : IllegalStateException("TAB_LIMIT_REACHED:$limit")

/**
 * Tab 元数据与 WebView 实例拆分管理：恢复会话不等于恢复全部渲染器。
 * 当前 Tab 与活跃自动化 Tab 是不可驱逐集合，普通后台 Tab 按 LRU 共享剩余配额。
 * 被回收的 Tab 保留 URL、标题、分组和桌面模式，下次选中时创建新 WebView。
 * WebView 生命周期集中在 initialize/release，避免其他模块保留已失效实例。
 */
class TabSessionManager(
    private val host: FrameLayout,
    private val repository: BrowserTabRepository,
    private val focusStrategy: TabFocusStrategy,
    private val webViewFactory: (tabId: String, groupId: String, desktopMode: Boolean) -> WebView,
    private val engineFactory: (tabId: String) -> WebAutomationEngine,
    private val beforeTabClosed: (tabId: String, webView: WebView?) -> Unit,
    private val beforeWebViewReleased: (tabId: String, webView: WebView, rendererGone: Boolean) -> Unit,
    private val onWebViewInitialized: (tabId: String, webView: WebView) -> Unit,
    private val beforeGroupReleased: (groupId: String, lastWebView: WebView) -> Unit,
    private val onGroupDeleted: (groupId: String) -> Unit,
    private val onSelectionChanged: (BrowserTabSession) -> Unit,
    private val onTabsChanged: (List<BrowserTabSession>) -> Unit,
    private val onDesktopModeChanged: (BrowserTabSession) -> Unit,
    private val defaultTitle: () -> String,
    private val defaultGroupName: (position: Int) -> String,
    private val maxTabs: Int = DEFAULT_MAX_TABS,
    initialLiveWebViewLimit: Int,
    // 标题/网址这类可合并的高频元数据由调用方决定写入线程；默认同步写库，测试与旧调用方行为不变。
    private val pageMetadataWriter: (BrowserTabPageMetadata) -> Unit = { repository.updatePageMetadata(it) },
) {
    private val groups = LinkedHashMap<String, BrowserTabGroupSession>()
    private val tabs = LinkedHashMap<String, BrowserTabSession>()
    private val historyResetTracker = HistoryResetTracker()
    private val automationPinnedTabIds = linkedSetOf<String>()
    // 正在独立小窗中播放视频的来源页；与自动化页一样保持运行、不被回收，小窗结束后撤销。
    private var mediaPinnedTabId: String? = null
    private var accessSequence = 0L
    private var liveWebViewLimit = TabWebViewPoolPolicy.requireSelectable(initialLiveWebViewLimit)

    var activeTabId: String? = null
        private set

    /**
     * 冷启动先恢复所有 Tab 元数据，只通过 selectTab 初始化一个当前 WebView。
     * 后台记录不触发 URL 加载，因此不会在首屏阶段抢占网络与渲染内存。
     */
    fun restoreOrCreate(defaultUrl: String) {
        val records = repository.listTabs()
        val groupRecords = repository.listGroups()
        val usedGroupIds = records.mapTo(linkedSetOf(), BrowserTabRecord::groupId)
        groupRecords.filter { it.id !in usedGroupIds }.forEach {
            repository.deleteGroup(it.id)
            onGroupDeleted(it.id)
        }
        groupRecords.filter { it.id in usedGroupIds }.forEach(::restoreGroup)
        records.map(BrowserTabRecord::groupId).distinct().filter { it !in groups }.forEach { groupId ->
            val recovered = newGroup(groupId, nextDefaultGroupName(), groups.size)
            groups[recovered.id] = recovered
            repository.saveGroup(recovered.toRecord())
        }
        if (records.isEmpty()) {
            createTab(defaultUrl)
            return
        }
        allGroups().forEach { group ->
            records.filter { it.groupId == group.id }.sortedBy(BrowserTabRecord::position).forEach(::createFromRecord)
        }
        val selected = records.firstOrNull { it.active }?.id ?: allTabs().first().id
        selectTab(selected)
        notifyTabsChanged()
    }

    /** 普通新 Tab 加入当前分组，因此复用该分组的站点状态。 */
    fun createTab(url: String, title: String = defaultTitle(), select: Boolean = true): BrowserTabSession {
        if (tabs.size >= maxTabs) throw TabLimitReachedException(maxTabs)
        val group = activeTab()?.let { groups[it.groupId] }
            ?: allGroups().firstOrNull()
            ?: createGroup(nextDefaultGroupName())
        return createTabInGroup(group.id, url, title, select)
    }

    /** 分组记录只是创建首个 Tab 的内部步骤，不向 UI 发布中间空状态。 */
    private fun createGroup(name: String): BrowserTabGroupSession {
        val group = newGroup(UUID.randomUUID().toString(), name, nextGroupPosition())
        // 分组写入成功后才发布到内存；失败不能留下可选中的幽灵分组。
        repository.saveGroup(group.toRecord())
        groups[group.id] = group
        return group
    }

    /** 创建新隔离分组，并将目标页作为首个选中 Tab 打开。 */
    fun createTabInNewGroup(
        url: String,
        title: String = defaultTitle(),
    ): BrowserTabSession {
        if (tabs.size >= maxTabs) throw TabLimitReachedException(maxTabs)
        val group = createGroup(nextDefaultGroupName())
        return createTabInGroup(group.id, url, title, select = true)
    }

    fun createTabInGroup(
        groupId: String,
        url: String,
        title: String = defaultTitle(),
        select: Boolean = true,
    ): BrowserTabSession {
        if (tabs.size >= maxTabs) throw TabLimitReachedException(maxTabs)
        requireNotNull(groups[groupId]) { "UNKNOWN_TAB_GROUP" }
        val record = BrowserTabRecord(
            id = UUID.randomUUID().toString(),
            groupId = groupId,
            url = url,
            title = title,
            position = tabsInGroup(groupId).size,
            active = select,
            desktopMode = false,
            updatedAtEpochMs = System.currentTimeMillis(),
        )
        repository.saveTab(record)
        val session = createFromRecord(record)
        if (select) selectTab(session.id)
        notifyTabsChanged()
        return session
    }

    fun renameGroup(groupId: String, name: String) {
        val normalized = name.trim()
        require(normalized.isNotEmpty() && normalized.length <= MAX_GROUP_NAME_LENGTH) { "INVALID_GROUP_NAME" }
        val group = groups[groupId] ?: return
        // 标题先提交后投影，失败时继续显示原名称供用户重试。
        repository.saveGroup(group.toRecord().copy(name = normalized))
        group.name = normalized
        notifyTabsChanged()
    }

    /**
     * 选中是普通 Tab 唯一必然创建 WebView 的入口。
     * 先初始化再切换 activeTabId，保证选中回调观察到可用实例。
     * 切换完成后再执行 LRU，旧当前页才可成为候选。
     */
    fun selectTab(tabId: String) {
        val selected = tabs[tabId] ?: return
        initializeWebView(selected)
        // 数据库拒绝选择时，不改变内存当前页和焦点。
        repository.setActiveTab(tabId)
        activeTabId = tabId
        touch(selected)
        focusStrategy.applySelection(allTabs(), tabId)
        trimLiveWebViews()
        applyBackgroundPausing()
        onSelectionChanged(selected)
        notifyTabsChanged()
    }

    fun closeTab(tabId: String, fallbackUrl: String): BrowserTabSession {
        val closing = tabs[tabId] ?: return requireActiveTab()
        val ordered = allTabs()
        val closingIndex = ordered.indexOfFirst { it.id == tabId }
        val sourceGroupId = closing.groupId
        // 下一当前项按原有显示顺序选择，事务与 UI 必须使用同一候选。
        val remainingOrder = ordered.filter { it.id != tabId }
        // 关闭后台页保留当前页；关闭最后一页时才允许暂时没有后继。
        val nextActive = if (activeTabId == tabId) {
            remainingOrder.getOrNull(closingIndex.coerceAtMost(remainingOrder.lastIndex))?.id
        } else activeTabId
        // 关闭的持久化边界同样先于站点数据清理；写入失败保留完整旧会话。
        // 仓储同时删除、补位和保存 active，进程此时退出也没有半排好的列表。
        repository.closeTabRecord(tabId, nextActive)
        if (tabsInGroup(sourceGroupId).size == 1) {
            beforeGroupReleased(sourceGroupId, ensureWebViewForGroupRelease(closing))
        }
        destroyTabSession(closing)
        tabs.remove(tabId)
        // 位置已经持久化，仅把成功提交的顺序投影到剩余对象。
        tabsInGroup(sourceGroupId).forEachIndexed { index, tab -> tab.position = index }
        deleteGroupIfEmpty(sourceGroupId)

        if (tabs.isEmpty()) return createTab(fallbackUrl)
        if (activeTabId == tabId) {
            val remaining = allTabs()
            selectTab(remaining[closingIndex.coerceAtMost(remaining.lastIndex)].id)
        } else {
            notifyTabsChanged()
        }
        return requireActiveTab()
    }

    /**
     * 组内重排保留存活的 WebView；跨组移动会销毁它并在目标 Profile 中新建 WebView，只携带 URL 与安全的 Tab 元数据。
     */
    fun moveTab(tabId: String, targetGroupId: String, targetIndex: Int): BrowserTabSession {
        val source = requireNotNull(tabs[tabId]) { "UNKNOWN_TAB" }
        requireNotNull(groups[targetGroupId]) { "UNKNOWN_TAB_GROUP" }
        if (source.groupId == targetGroupId) {
            reorderWithinGroup(source, targetIndex)
            return source
        }

        val sourceGroupId = source.groupId
        val wasActive = source.id == activeTabId
        val sourceWasLive = source.webViewOrNull != null
        val currentUrl = source.webViewOrNull?.url ?: source.url
        val currentTitle = source.webViewOrNull?.title.orEmpty().ifBlank { source.title }
        // WebView 的当前 URL 可能晚于持久化记录，提交前捕获同一个页面快照。
        // 规划不销毁源实例、不复制 Cookie，也不改动内存列表。
        val planned = TabOrderPlanner.move(
            allTabs().map { tab ->
                tab.toRecord(tab.id == activeTabId).let { record ->
                    if (tab.id == source.id) record.copy(url = currentUrl, title = currentTitle) else record
                }
            },
            tabId, targetGroupId, targetIndex,
        )
        // 提交失败时下面的 Cookie 清理和 WebView 销毁均不会发生，用户可以原地重试。
        repository.applyTabOrder(planned)
        if (tabsInGroup(sourceGroupId).size == 1) {
            beforeGroupReleased(sourceGroupId, ensureWebViewForGroupRelease(source))
        }
        destroyTabSession(source)
        tabs.remove(source.id)
        // 只有移动页需要新 Profile 实例，其他页面仅更新位置并保留浏览上下文。
        planned.filter { it.id != source.id }.forEach { record ->
            tabs[record.id]?.position = record.position
        }
        // 新页面只取得安全元数据，源组的历史、脚本和媒体许可不会随移动传播。
        val movedRecord = planned.single { it.id == source.id }
        val moved = createFromRecord(movedRecord)
        if (sourceWasLive || wasActive || isPinned(source.id)) initializeWebView(moved)
        deleteGroupIfEmpty(sourceGroupId)
        if (wasActive) {
            selectTab(moved.id)
        } else {
            activeTabId?.let { focusStrategy.applySelection(allTabs(), it) }
            trimLiveWebViews()
            notifyTabsChanged()
        }
        return moved
    }

    fun discardEmptyGroups() {
        allGroups().filter { tabsInGroup(it.id).isEmpty() }.forEach { deleteGroup(it.id) }
        notifyTabsChanged()
    }

    fun updateTab(tabId: String, url: String, title: String) {
        val tab = tabs[tabId] ?: return
        tab.url = url
        tab.title = title.ifBlank { defaultTitle() }
        // 内存先行并立即刷新列表；持久化只写网址与标题两列，可由后台串行队列合并。
        pageMetadataWriter(BrowserTabPageMetadata(tab.id, tab.url, tab.title, System.currentTimeMillis()))
        notifyTabsChanged()
    }

    /**
     * 在主框架导航开始时持久化目标 URL，防止不可达页面因没有 onPageFinished 而丢失会话目标。
     * 标题只能由完成页更新，避免用尚未加载的 URL 覆盖已有标题。
     */
    fun updateTabUrlForStartedNavigation(tabId: String, url: String) {
        val tab = tabs[tabId] ?: return
        tab.url = url
        // 标题传 null 表示保留原值，与 withStartedNavigationUrl 的整行语义一致。
        pageMetadataWriter(BrowserTabPageMetadata(tab.id, url, title = null, System.currentTimeMillis()))
        notifyTabsChanged()
    }

    fun setDesktopMode(tabId: String, enabled: Boolean) {
        val tab = tabs[tabId] ?: return
        if (tab.desktopMode == enabled) return
        tab.desktopMode = enabled
        repository.saveTab(tab.toRecord(tab.id == activeTabId))
        onDesktopModeChanged(tab)
        notifyTabsChanged()
    }

    fun activeTab(): BrowserTabSession? = activeTabId?.let(tabs::get)

    fun findTab(tabId: String): BrowserTabSession? = tabs[tabId]

    fun findGroup(groupId: String): BrowserTabGroupSession? = groups[groupId]

    fun allGroups(): List<BrowserTabGroupSession> = groups.values.sortedBy(BrowserTabGroupSession::position)

    fun tabsInGroup(groupId: String): List<BrowserTabSession> =
        tabs.values.filter { it.groupId == groupId }.sortedBy(BrowserTabSession::position)

    fun allTabs(): List<BrowserTabSession> = allGroups().flatMap { tabsInGroup(it.id) }

    /** 仅返回当前占用实例配额的 Tab，用于广播设置和资源清理。 */
    fun liveTabs(): List<BrowserTabSession> = allTabs().filter { it.webViewOrNull != null }

    /** 隐私清理等低频操作可按 Tab 短暂取得 Profile 实例，完成后仍回到配额约束。 */
    fun <T> withWebView(tabId: String, action: (WebView) -> T): T? {
        val tab = tabs[tabId] ?: return null
        val temporary = tab.webViewOrNull == null
        return try {
            action(initializeWebView(tab, loadPage = false))
        } finally {
            if (temporary && tab.id != activeTabId && !isPinned(tab.id)) {
                releaseWebView(tab, rendererGone = false)
            }
            trimLiveWebViews()
        }
    }

    /** 自动化集合是完整快照；新固定页立即初始化，结束后再参与 LRU 回收。 */
    fun updateAutomationPinnedTabs(tabIds: Set<String>) {
        automationPinnedTabIds.clear()
        automationPinnedTabIds.addAll(tabIds.filter(tabs::containsKey))
        automationPinnedTabIds.mapNotNull(tabs::get).forEach {
            initializeWebView(it)
            touch(it)
        }
        activeTabId?.let { focusStrategy.applySelection(allTabs(), it) }
        trimLiveWebViews()
        applyBackgroundPausing()
    }

    /** 视频进入独立小窗时固定来源页，切换标签后它不会被 onPause 或 LRU 回收打断；null 撤销。 */
    fun updateMediaPinnedTab(tabId: String?) {
        mediaPinnedTabId = tabId?.takeIf(tabs::containsKey)
        trimLiveWebViews()
        applyBackgroundPausing()
    }

    private fun isPinned(tabId: String): Boolean = tabId in automationPinnedTabIds || tabId == mediaPinnedTabId

    /**
     * 内存紧张时释放所有普通后台页的 WebView，只保留当前页与自动化固定页。
     * 被释放的 Tab 保留网址与标题，下次选中时按网址重建；配额设置本身不变。
     */
    fun releaseBackgroundWebViews() {
        liveTabs()
            .filter { it.id != activeTabId && !isPinned(it.id) }
            .forEach { releaseWebView(it, rendererGone = false) }
    }

    /** 设置缩小后立即回收普通后台页；当前页和自动化页允许必要的临时超额。 */
    fun updateLiveWebViewLimit(limit: Int) {
        liveWebViewLimit = TabWebViewPoolPolicy.requireSelectable(limit)
        trimLiveWebViews()
    }

    /** 渲染进程已失效的实例不可复用，原位销毁后按已持久化 URL 重建。 */
    fun recoverAfterRenderProcessGone(tabId: String, failedWebView: WebView): WebView? {
        val tab = tabs[tabId] ?: return null
        if (tab.webViewOrNull !== failedWebView) return tab.webViewOrNull
        releaseWebView(tab, rendererGone = true)
        val recovered = runCatching { initializeWebView(tab) }.getOrNull()
        activeTabId?.let { focusStrategy.applySelection(allTabs(), it) }
        trimLiveWebViews()
        return recovered
    }

    /**
     * 当前页没有可回退历史时，仅将指定 Tab 返回首页，不改变 Tab 数量或当前选中项。
     * 首页加载完成后再次清空历史，避免旧页面作为首页的上一条记录重新出现。
     */
    fun resetTabToHome(tabId: String, homeUrl: String): BrowserTabSession? {
        val tab = tabs[tabId] ?: return null
        resetTabStateToHome(tab, homeUrl)
        if (tab.id == activeTabId) onSelectionChanged(tab)
        notifyTabsChanged()
        return tab
    }

    /**
     * 历史清理必须同时改写所有 Tab 的持久化目标。
     * 只对存活 WebView 立即导航；休眠 Tab 下次初始化时再加载首页。
     * 这样既满足清理语义，也不会为一次全局操作创建所有 WebView。
     */
    fun clearHistoryAndResetAllTabsToHome(homeUrl: String) {
        allTabs().forEach { tab -> resetTabStateToHome(tab, homeUrl) }
        activeTab()?.let(onSelectionChanged)
        notifyTabsChanged()
    }

    private fun resetTabStateToHome(tab: BrowserTabSession, homeUrl: String) {
        tab.webViewOrNull?.stopLoading()
        tab.webViewOrNull?.clearHistory()
        tab.url = homeUrl
        tab.title = defaultTitle()
        repository.saveTab(tab.toRecord(tab.id == activeTabId))
        tab.webViewOrNull?.let { webView ->
            // 标记必须早于 loadUrl，确保同步到达的 onPageStarted 能识别本次首页导航。
            historyResetTracker.markPending(tab.id, homeUrl)
            webView.loadUrl(homeUrl)
        }
    }

    fun clearAllWebViewCaches() {
        liveTabs().forEach { it.webView.clearCache(true) }
    }

    fun markHistoryResetHomeNavigationStarted(tabId: String, startedUrl: String) {
        historyResetTracker.markHomeNavigationStarted(tabId, startedUrl)
    }

    fun clearHistoryAfterResetHomeFinished(tabId: String) {
        if (historyResetTracker.consumeAfterHomeFinished(tabId)) tabs[tabId]?.webViewOrNull?.clearHistory()
    }

    /** 进程退出时保留分组 Profile；只有显式删除分组才会移除它们。 */
    fun destroy() {
        liveTabs().forEach { tab -> releaseWebView(tab, rendererGone = false) }
        tabs.clear()
        groups.clear()
        automationPinnedTabIds.clear()
        historyResetTracker.clear()
        activeTabId = null
    }

    private fun restoreGroup(record: BrowserTabGroupRecord) {
        groups[record.id] = BrowserTabGroupSession(record.id, record.name, record.position)
    }

    private fun newGroup(id: String, name: String, position: Int): BrowserTabGroupSession =
        BrowserTabGroupSession(id, name, position)

    private fun createFromRecord(record: BrowserTabRecord): BrowserTabSession {
        val engine = engineFactory(record.id)
        val session = BrowserTabSession(
            id = record.id,
            automationEngine = engine,
            groupId = record.groupId,
            url = record.url,
            title = record.title,
            position = record.position,
            desktopMode = record.desktopMode,
        )
        tabs[record.id] = session
        return session
    }

    /**
     * 实例创建、Profile 绑定、宿主挂载和自动化恢复必须保持固定顺序。
     * webViewOrNull 在回调前赋值，防止自动化状态回调重入创建同一 Tab。
     * loadPage=false 只用于 Profile 级操作，禁止隐式访问休眠 Tab 的原 URL。
     * 自动化会话若已恢复导航，不再重复 loadUrl 覆盖其进度。
     */
    private fun initializeWebView(tab: BrowserTabSession, loadPage: Boolean = true): WebView {
        tab.webViewOrNull?.let { return it }
        val webView = webViewFactory(tab.id, tab.groupId, tab.desktopMode)
        tab.webViewOrNull = webView
        host.addView(
            webView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        focusStrategy.onTabCreated(webView)
        val resumedAutomation = tab.automationEngine.attach(webView)
        onWebViewInitialized(tab.id, webView)
        if (loadPage && !resumedAutomation) webView.loadUrl(tab.url)
        touch(tab)
        // 新建的后台页（例如“在后台打开”）一创建就进入暂停态。
        applyBackgroundPausing()
        return webView
    }

    /**
     * 非当前且非自动化的后台页调用 WebView.onPause，停止动画、视频与地理位置等可安全暂停的处理；
     * 它不暂停 JavaScript，因此不会打断页面逻辑。切回前台或成为自动化目标时恢复。
     * 不调用进程级 pauseTimers：签到临时 WebView 与后台音频播放都依赖 JS 定时器。
     */
    private fun applyBackgroundPausing() {
        liveTabs().forEach { tab ->
            val webView = tab.webViewOrNull ?: return@forEach
            val shouldRun = tab.id == activeTabId || isPinned(tab.id)
            if (shouldRun == !tab.webViewPaused) return@forEach
            if (shouldRun) webView.onResume() else webView.onPause()
            tab.webViewPaused = !shouldRun
        }
    }

    /** 删除最后一个分组 Tab 时需要一个已绑定 Profile 的实例清理站点数据。 */
    private fun ensureWebViewForGroupRelease(tab: BrowserTabSession): WebView =
        initializeWebView(tab, loadPage = false)

    /** 单调序号比时钟更适合 LRU，不受系统时间调整影响。 */
    private fun touch(tab: BrowserTabSession) {
        accessSequence += 1L
        tab.lastAccessOrder = accessSequence
    }

    /**
     * 每轮只回收一个最旧普通后台页，然后重新计算存活集合。
     * 回收回调可能改变自动化状态，不在旧列表上连续执行。
     * 如果只剩当前页与自动化页，策略返回 null 并保留必要超额。
     */
    private fun trimLiveWebViews() {
        while (liveTabs().size > liveWebViewLimit) {
            val live = liveTabs()
            val candidateId = TabWebViewPoolPolicy.evictionCandidate(
                entries = live.map { tab ->
                    TabWebViewPoolEntry(
                        tabId = tab.id,
                        lastAccessOrder = tab.lastAccessOrder,
                        active = tab.id == activeTabId,
                        automationPinned = isPinned(tab.id),
                    )
                },
                limit = liveWebViewLimit,
            ) ?: return
            val candidate = tabs[candidateId] ?: return
            releaseWebView(candidate, rendererGone = false)
        }
    }

    /**
     * 释放前先撤销所有绑定 WebView 的回调和脚本引用。
     * rendererGone 禁止对已失效渲染器再执行清理脚本。
     * detach 保留 Coordinator 中的任务快照，重建后由 attach 恢复。
     * 最后才清空 webViewOrNull，使释放钩子能校验它正在处理的旧实例。
     */
    private fun releaseWebView(tab: BrowserTabSession, rendererGone: Boolean) {
        val webView = tab.webViewOrNull ?: return
        beforeWebViewReleased(tab.id, webView, rendererGone)
        tab.automationEngine.detach()
        host.removeView(webView)
        runCatching(webView::destroy)
        tab.webViewOrNull = null
        tab.webViewPaused = false
    }

    private fun reorderWithinGroup(tab: BrowserTabSession, targetIndex: Int) {
        val planned = TabOrderPlanner.move(
            tabsInGroup(tab.groupId).map { it.toRecord(it.id == activeTabId) },
            tab.id, tab.groupId, targetIndex,
        )
        // 内存排序也在事务成功之后投影，失败不留下“看似已移动”的 UI。
        repository.applyTabOrder(planned)
        planned.forEach { record -> tabs[record.id]?.position = record.position }
        notifyTabsChanged()
    }

    private fun destroyTabSession(tab: BrowserTabSession) {
        beforeTabClosed(tab.id, tab.webViewOrNull)
        historyResetTracker.remove(tab.id)
        automationPinnedTabIds.remove(tab.id)
        if (mediaPinnedTabId == tab.id) mediaPinnedTabId = null
        releaseWebView(tab, rendererGone = false)
    }

    private fun deleteGroupIfEmpty(groupId: String) {
        if (tabsInGroup(groupId).isEmpty()) deleteGroup(groupId)
    }

    private fun deleteGroup(groupId: String) {
        // 数据库确认空组已删除之后才移除内存记录和 Profile。
        // 清理失败仍能保留可诊断的业务边界，不先让内存假装完成。
        if (groupId !in groups) return
        repository.deleteGroup(groupId)
        groups.remove(groupId)
        onGroupDeleted(groupId)
        // 仓储已在删除事务中重排父组，此处不再逐组重复写入。
        allGroups().forEachIndexed { index, group ->
            group.position = index
        }
    }

    private fun BrowserTabSession.toRecord(active: Boolean): BrowserTabRecord = BrowserTabRecord(
        id = id,
        groupId = groupId,
        url = url,
        title = title,
        position = position,
        active = active,
        desktopMode = desktopMode,
        updatedAtEpochMs = System.currentTimeMillis(),
    )

    private fun BrowserTabGroupSession.toRecord(): BrowserTabGroupRecord = BrowserTabGroupRecord(
        id = id,
        name = name,
        position = position,
        updatedAtEpochMs = System.currentTimeMillis(),
    )

    private fun requireActiveTab(): BrowserTabSession =
        requireNotNull(activeTab()) { "NO_ACTIVE_TAB" }

    private fun nextGroupPosition(): Int = (groups.values.maxOfOrNull { it.position } ?: -1) + 1

    private fun nextDefaultGroupName(): String {
        var index = 0
        val existingNames = groups.values.mapTo(hashSetOf(), BrowserTabGroupSession::name)
        while (defaultGroupName(index) in existingNames) index += 1
        return defaultGroupName(index)
    }

    private fun notifyTabsChanged() {
        onTabsChanged(allTabs())
    }

    companion object {
        const val DEFAULT_MAX_TABS = 20
        const val MAX_GROUP_NAME_LENGTH = 40
    }

}
