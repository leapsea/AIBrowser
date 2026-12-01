package com.leapsea.aibrowser.ui.bookmarks

import android.app.AlertDialog
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.view.DragEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.appGraph
import com.leapsea.aibrowser.data.bookmarks.chrome.ChromeBookmarkDocument
import com.leapsea.aibrowser.data.bookmarks.chrome.ChromeBookmarkHtmlCodec
import com.leapsea.aibrowser.data.bookmarks.chrome.ChromeBookmarkItem
import com.leapsea.aibrowser.data.bookmarks.chrome.ChromeBookmarkParseError
import com.leapsea.aibrowser.data.bookmarks.chrome.ChromeBookmarkParseResult
import com.leapsea.aibrowser.domain.bookmarks.Bookmark
import com.leapsea.aibrowser.domain.bookmarks.BookmarkDraft
import com.leapsea.aibrowser.domain.bookmarks.BookmarkEntryDraft
import com.leapsea.aibrowser.domain.bookmarks.BookmarkIconPolicy
import com.leapsea.aibrowser.domain.bookmarks.BookmarkNode
import com.leapsea.aibrowser.domain.bookmarks.BookmarkNodeKind
import com.leapsea.aibrowser.domain.bookmarks.BookmarkTreeDraft
import com.leapsea.aibrowser.domain.bookmarks.FolderDraft
import com.leapsea.aibrowser.domain.bookmarks.HomePagePolicy
import com.leapsea.aibrowser.domain.ordering.DragEdgeAutoScrollPolicy
import com.leapsea.aibrowser.domain.ordering.StableIdDragOrderPolicy
import com.leapsea.aibrowser.ui.base.BaseChildActivity
import com.leapsea.aibrowser.ui.base.ScreenViewModelFactory
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 收藏管理是与浏览页生命周期隔离的独立页面。
 *
 * 它不会保存 WebView、Tab 或 BrowserActivity 引用。
 * 页面只从 appGraph 的仓储读取收藏快照。
 * 仓储返回的顺序必须原样保留给用户。
 * 搜索属于显示过滤，不是新的排序规则。
 * 所以每次搜索都从同一份快照派生行。
 * 恢复页面时必须重读，避免其他入口的修改滞后。
 * 重读时不能清空用户正在输入的查询。
 * 空收藏与搜索无结果对用户的恢复路径不同。
 * 读取异常也不能伪装成一个空收藏集合。
 * 读取错误提供重试，但不提供会误导的旧数据。
 * 行主体只负责选择打开，不承担编辑或删除。
 * 右侧 48dp 控件点按打开管理菜单，长按拖动同层节点排序。
 * 图标是装饰性辅助信息，不能成为额外焦点。
 * 图标字节只经 BookmarkIconStore 获得。
 * 任何图标读取或解码异常都降级为安全的本地占位。
 * 编辑 URL 统一复用首页 URL 规范化策略。
 * 这样当前页收藏和管理页不会出现两套 HTTP(S) 规则。
 * 编辑必须保留原稳定 ID，不能退化为删除再新增。
 * 同域 URL 更新才可以沿用本地图标路径。
 * 跨域更新清空图标，避免错误归属站点图标。
 * 重复 URL 在写入前明确提示给用户。
 * 写入失败时编辑输入不得被关闭或清空。
 * 删除需要二次确认，默认操作始终是取消。
 * 删除失败保留页面上的原行，避免视觉状态谎报成功。
 * 所有实际修改只记录为一个 changed 布尔值。
 * changed 不代表必须导航，只代表首页需要刷新。
 * 打开 URL 也通过结果值返回，而不是跨 Activity 调用。
 * 返回结果不携带任何 Activity 或 WebView 静态引用。
 * 无修改的系统返回保持 RESULT_CANCELED 语义。
 * 有修改的系统返回即使没有打开 URL 也必须通知浏览页。
 * 浏览页最终负责验证 URL 并绑定当前活动标签。
 * 管理页不创建标签页，从而保持用户的标签模型稳定。
 */
class BookmarkManagementActivity : BaseChildActivity() {
    private val graph by lazy { appGraph }
    private val viewModel by viewModels<BookmarkManagementViewModel> {
        ScreenViewModelFactory {
            BookmarkManagementViewModel(graph.bookmarkRepository, graph.bookmarkIconStore)
        }
    }
    // SAF 合约仅返回本次选择的 URI；页面和 Coordinator 都不会持久化文档授权或内容。
    private val bookmarkImportLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> uri?.let(::importChromeBookmarks) }
    private val bookmarkExportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/html"),
    ) { uri -> uri?.let(::exportChromeBookmarks) }
    // 列表必须保留平台回收边界，不能因树节点增长退化为持有全部行 View 的 LinearLayout。
    private lateinit var list: ListView
    private lateinit var state: TextView
    private lateinit var stateDetail: TextView
    private lateinit var retry: TextView
    private lateinit var search: EditText
    private lateinit var breadcrumbs: LinearLayout
    private lateinit var bookmarkTransferImport: TextView
    private lateinit var bookmarkTransferExport: TextView
    private var currentParentId: String? = null
    private var currentNodes: List<BookmarkNode> = emptyList()
    private var treeNodes: List<BookmarkNode> = emptyList()
    private var loadState = BookmarkManagementListStatePolicy.LoadState.CONTENT
    private var changed = false
    private lateinit var rowsAdapter: BookmarkRowsAdapter
    // 拖放期间只保存稳定 ID 和进入拖放前的顺序，不持有节点或数据库对象。
    private var draggedNodeId: String? = null
    private var dragOriginalIds: List<String>? = null
    private var dragPersisted = false
    private var lastEdgeScrollAtMs = -EDGE_SCROLL_COOLDOWN_MS
    private var transferUiAlive = false
    // Coordinator 不持有 Activity；监听只在页面可见期间把后台完成事件投影为固定布局和 Toast。
    private val transferStateListener = BookmarkTransferCoordinator.StateListener {
        runOnUiThread {
            if (transferUiAlive && !isFinishing && !isDestroyed) renderBookmarkTransferState()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setChildContentView(R.layout.activity_bookmark_management, R.string.bookmark_list_title)
        list = findViewById(R.id.bookmark_management_list)
        // Adapter 在页面存活期间唯一，目录切换只替换数据集，避免重新创建滚动容器丢失回收池。
        rowsAdapter = BookmarkRowsAdapter()
        list.adapter = rowsAdapter
        // ListView 自身接收拖放坐标，滚动中新出现的回收行无需重新加入拖放会话。
        list.setOnDragListener { _, event -> handleBookmarkDrag(event) }
        state = findViewById(R.id.bookmark_management_state)
        stateDetail = findViewById(R.id.bookmark_management_state_detail)
        retry = findViewById(R.id.bookmark_management_retry)
        search = findViewById(R.id.bookmark_management_search)
        breadcrumbs = findViewById(R.id.bookmark_management_breadcrumbs)
        bookmarkTransferImport = findViewById(R.id.bookmark_transfer_import)
        bookmarkTransferExport = findViewById(R.id.bookmark_transfer_export)
        changed = BookmarkManagementContract.restoredChanged(
            savedInstanceState?.getBoolean(BookmarkManagementContract.STATE_CHANGED),
        )
        currentParentId = savedInstanceState?.getString(BookmarkManagementContract.STATE_CURRENT_PARENT_ID)
        viewModel.restore(currentParentId, changed)
        viewModel.state.observe(this, ::renderState)
        viewModel.projection.observe(this, ::renderProjectedRows)
        // API 33+ 的系统预测返回与标题栏返回共用目录语义，避免手势直接越过当前目录关闭页面。
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
            ) { handleBookmarkManagementBack() }
        }
        setChildBackAction(::handleBookmarkManagementBack)
        setChildIconAction(R.drawable.ic_folder_add, R.string.bookmark_folder_create) { showFolderEditor() }
        findViewById<View>(R.id.bookmark_management_create_bookmark).setOnClickListener { showEditor() }
        bookmarkTransferImport.setOnClickListener {
            bookmarkImportLauncher.launch(arrayOf("text/html"))
        }
        bookmarkTransferExport.setOnClickListener {
            bookmarkExportLauncher.launch(bookmarkExportFileName())
        }
        // 读取失败后重试重用同一渲染路径，避免恢复后遗留错误覆盖层。
        retry.setOnClickListener { loadBookmarks() }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            // 仅重绘显示快照；输入期间绝不触发仓储查询或写入，避免按键造成 I/O 抖动。
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = renderRows()
            override fun afterTextChanged(text: Editable?) = Unit
        })
    }

    override fun onResume() {
        super.onResume()
        renderBookmarkTransferState()
        // query 留在输入框中，重载仅替换数据快照以遵守返回页面后的最新状态。
        loadBookmarks()
    }

    override fun onStart() {
        super.onStart()
        transferUiAlive = true
        BookmarkTransferCoordinator.addStateListener(transferStateListener)
    }

    override fun onStop() {
        transferUiAlive = false
        BookmarkTransferCoordinator.removeStateListener(transferStateListener)
        // ViewModel 可跨越配置重建，但页面离开后迟到的目录读取不应驱动旧视图。
        viewModel.cancelPendingLoads()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        // 成功写库后的 changed 必须跨重建保留，否则 Browser 不会刷新已经打开的内置首页。
        outState.putBoolean(BookmarkManagementContract.STATE_CHANGED, changed)
        outState.putString(BookmarkManagementContract.STATE_CURRENT_PARENT_ID, currentParentId)
        super.onSaveInstanceState(outState)
    }

    private fun handleBookmarkManagementBack() {
        // 目录内返回优先回到直接父级，根目录才结束页面，保证手势与标题栏的导航语义完全一致。
        // 不委托平台旧 override，避免 Android 13+ predictive back 绕过目录层级而直接关闭管理页。
        if (currentParentId != null) navigateTo(parentOf(currentParentId)) else finishWithResult()
    }

    // 旧回调只服务 API 26–32；注解避免 Lint 把必要的兼容入口误判为 Android 13 手势冲突。
    @SuppressLint("GestureBackNavigation", "MissingSuperCall")
    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onBackPressed() {
        // API 26–32 没有预测返回分发器；保留同一入口以确保物理键与标题栏不会产生不同导航结果。
        handleBookmarkManagementBack()
    }

    private fun loadBookmarks() {
        viewModel.load(currentParentId)
    }

    private fun renderState(next: BookmarkManagementState) {
        currentParentId = next.currentParentId
        treeNodes = next.treeNodes
        currentNodes = next.currentNodes
        changed = next.changed
        loadState = BookmarkManagementListStatePolicy.stateAfterLoad(!next.loadFailed)
        if (next.loadFailed) {
            rowsAdapter.submit(emptyList(), showPath = false)
            showState(R.string.bookmark_management_load_failed, R.string.bookmark_management_load_failed_detail)
            retry.visibility = View.VISIBLE
        } else if (!next.loading) {
            renderRows()
        }
    }

    private fun renderRows() {
        // 渲染只消费已发布的内存快照，输入搜索字符不会在主线程发起数据库访问。
        // 失败态优先于搜索查询；TextWatcher 不得清掉“重试”这一唯一恢复操作。
        if (!BookmarkManagementListStatePolicy.canRenderSearch(loadState)) {
            rowsAdapter.submit(emptyList(), showPath = false)
            showState(R.string.bookmark_management_load_failed, R.string.bookmark_management_load_failed_detail)
            retry.visibility = View.VISIBLE
            return
        }
        val query = search.text.toString().trim()
        viewModel.project(query, " ${getString(R.string.bookmark_management_path_separator)} ")
    }

    private fun renderProjectedRows(projection: BookmarkRowsProjection) {
        if (!BookmarkManagementListStatePolicy.canRenderSearch(loadState)) return
        val query = search.text.toString().trim()
        // LiveData 重放也必须与当前输入/目录/快照匹配，防止重建瞬间展示旧搜索结果。
        if (projection.query != query || projection.parentId != currentParentId ||
            projection.index !== viewModel.currentState.index
        ) return
        val ordered = projection.rows
        renderBreadcrumbs()
        retry.visibility = View.GONE
        state.visibility = if (ordered.isEmpty()) View.VISIBLE else View.GONE
        stateDetail.visibility = View.GONE
        if (ordered.isEmpty()) {
            // 空目录与全树搜索未命中提供不同恢复提示，避免用户误以为收藏被整体清空。
            if (query.isEmpty()) showState(R.string.bookmark_management_current_folder_empty, R.string.bookmark_management_empty_detail)
            else showState(R.string.bookmark_management_search_empty)
        }
        // 搜索仅替换 Adapter 的只读列表，未命中或 50k 命中都不会建立等量子 View。
        rowsAdapter.submit(ordered, showPath = query.isNotEmpty())
    }

    /**
     * ListView 只请求屏幕附近的行，50k 搜索结果不会被一次性 inflate 为 View 树。
     * 行点击仍委托既有绑定函数，回收机制不改变打开、编辑、移动或删除的交互边界。
     * Adapter 只持有不可变节点引用，具体控件状态必须在每次 getView 时完全覆盖。
     * 这避免快速滚动后把上一行的路径、无障碍名称或危险操作带到新节点。
     */
    private inner class BookmarkRowsAdapter : BaseAdapter() {
        private var nodes: List<BookmarkNode> = emptyList()
        private var showPath = false

        fun submit(next: List<BookmarkNode>, showPath: Boolean) {
            // 输入来自已发布快照；Adapter 不就地排序或修改，避免与删除确认使用的树视图分叉。
            this.nodes = next
            this.showPath = showPath
            notifyDataSetChanged()
        }

        fun displayedIds(): List<String> = nodes.map(BookmarkNode::id)

        fun indexOf(nodeId: String): Int = nodes.indexOfFirst { it.id == nodeId }

        fun moveAtTarget(sourceId: String, targetId: String) {
            val reorderedIds = StableIdDragOrderPolicy.moveAtTarget(displayedIds(), sourceId, targetId)
            reorder(reorderedIds)
        }

        fun reorder(ids: List<String>) {
            val nodesById = nodes.associateBy(BookmarkNode::id)
            if (nodesById.keys != ids.toSet() || ids.size != nodes.size) return
            // Adapter 临时顺序不改写节点 position；只有仓储提交成功后 ViewModel 才发布新事实。
            nodes = ids.map(nodesById::getValue)
            notifyDataSetChanged()
        }

        override fun hasStableIds(): Boolean = true

        override fun getCount(): Int = nodes.size

        override fun getItem(position: Int): BookmarkNode = nodes[position]

        override fun getItemId(position: Int): Long = getItem(position).id.hashCode().toLong()

        // 两种行具有不同控件集合，显式类型让 ListView 只在同类行之间复用 convertView。
        override fun getViewTypeCount(): Int = 2

        override fun getItemViewType(position: Int): Int =
            if (getItem(position).kind == BookmarkNodeKind.FOLDER) 0 else 1

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val node = getItem(position)
            // 两种布局不互换复用，避免文件夹和收藏的操作按钮在滚动后残留错误监听器。
            return if (node.kind == BookmarkNodeKind.FOLDER) {
                val row = convertView ?: folderRow(parent)
                bindFolderRow(row, node, showPath)
                row
            } else {
                val bookmark = node.asBookmark() ?: return View(parent.context)
                val row = convertView ?: bookmarkRow(parent)
                bindBookmarkRow(row, bookmark, showPath)
                row
            }
        }
    }

    /**
     * 收藏保留原有打开、编辑、删除行为；右侧 48dp 触点兼顾管理菜单与长按排序。
     * 搜索态复用 URL 的次级行显示路径，避免增加高度不受控的第四文本行。
     * View 工厂不预绑定节点，首次创建与 convertView 回收都经过同一绑定路径。
     * 因而列表虚拟化不会让初次可见行和后续滚动行产生两套交互行为。
     */
    private fun bookmarkRow(parent: ViewGroup): View =
        LayoutInflater.from(this).inflate(R.layout.item_bookmark, parent, false)

    // 标题和 URL 是用户保存的内容；这里直接呈现原值，只有“路径 · URL”组合才交给格式化资源。
    @SuppressLint("SetTextI18n")
    private fun bindBookmarkRow(row: View, bookmark: Bookmark, showPath: Boolean) {
        row.tag = bookmark.id
        row.findViewById<TextView>(R.id.bookmark_row_title).text = bookmark.title
        row.findViewById<TextView>(R.id.bookmark_row_url).text = bookmark.url
        // 路径仅在全树搜索出现，目录浏览仍保持紧凑的原始 URL 信息层级。
        if (showPath) {
            // 搜索覆盖全树时路径是区分同名链接的唯一目录上下文，目录浏览则不额外占据一行高度。
            row.findViewById<TextView>(R.id.bookmark_row_url).text = getString(
                R.string.bookmark_management_search_path_url,
                pathFor(bookmark.parentId),
                bookmark.url,
            )
        }
        bindIcon(row.findViewById(R.id.bookmark_row_icon_container), bookmark)
        row.findViewById<View>(R.id.bookmark_row_content).apply {
            // URL 一并读出，能让同名收藏在 TalkBack 中仍被明确区分。
            contentDescription = getString(R.string.bookmark_management_open_named, bookmark.title, bookmark.url)
            setOnClickListener { openBookmark(bookmark) }
            setOnLongClickListener {
                showBookmarkOpenActions(bookmark)
                true
            }
        }
        row.findViewById<ImageButton>(R.id.bookmark_row_more).apply {
            contentDescription = getString(
                if (showPath) R.string.bookmark_management_bookmark_actions_named
                else R.string.bookmark_management_actions_and_reorder_named,
                bookmark.title,
            )
            setOnClickListener { anchor -> showBookmarkManagementActions(anchor, bookmark) }
            setOnLongClickListener(if (showPath) null else View.OnLongClickListener {
                beginBookmarkDrag(row, bookmark.id)
            })
            accessibilityDelegate = if (showPath) null else bookmarkReorderAccessibilityDelegate(bookmark.id)
        }
    }

    /** 编辑、移动和删除收敛到单个点按菜单，长按同一控件启动排序。 */
    private fun showBookmarkManagementActions(anchor: View, bookmark: Bookmark) {
        PopupMenu(this, anchor).apply {
            menu.add(R.string.bookmark_management_edit_title)
            menu.add(R.string.bookmark_management_move)
            menu.add(R.string.bookmark_management_delete)
            setOnMenuItemClickListener { item ->
                when (item.title.toString()) {
                    getString(R.string.bookmark_management_edit_title) -> showEditor(bookmark)
                    getString(R.string.bookmark_management_move) ->
                        showMovePicker(bookmark.id, bookmark.title, bookmark.parentId)
                    else -> confirmDelete(bookmark)
                }
                true
            }
            show()
        }
    }

    /**
     * 目录主体只负责进入，点按右侧控件显示管理菜单，长按则启动同层排序。
     * 搜索结果额外展示路径，使同名目录仍可被区分而不改变当前导航上下文。
     * 目录行与收藏行分属不同视图类型，保证菜单按钮不会污染收藏的编辑删除触点。
     * 目录路径只在搜索态展开，常规层级浏览仍能在 200% 字体下保留最小行高。
     */
    private fun folderRow(parent: ViewGroup): View =
        LayoutInflater.from(this).inflate(R.layout.item_bookmark_folder, parent, false)

    private fun bindFolderRow(row: View, folder: BookmarkNode, showPath: Boolean) {
        row.tag = folder.id
        // 回收视图须明确隐藏非搜索路径；不能依赖上一个目录行留下的 visibility。
        row.findViewById<TextView>(R.id.bookmark_folder_row_title).text = folder.title
        row.findViewById<TextView>(R.id.bookmark_folder_row_path).apply {
            visibility = if (showPath) View.VISIBLE else View.GONE
            text = pathFor(folder.parentId)
        }
        row.findViewById<View>(R.id.bookmark_folder_row_content).apply {
            contentDescription = getString(R.string.bookmark_folder_open_named, folder.title)
            setOnClickListener { navigateTo(folder.id) }
        }
        row.findViewById<ImageButton>(R.id.bookmark_folder_row_more).apply {
            contentDescription = getString(
                if (showPath) R.string.bookmark_management_folder_actions_named
                else R.string.bookmark_management_actions_and_reorder_named,
                folder.title,
            )
            setOnClickListener { anchor ->
                // 菜单在每次绑定时覆盖监听器，保证回收行不会对上一目录执行重命名、移动或删除。
                PopupMenu(this@BookmarkManagementActivity, anchor).apply {
                    menu.add(R.string.bookmark_management_rename)
                    menu.add(R.string.bookmark_management_move)
                    menu.add(R.string.bookmark_management_delete)
                    setOnMenuItemClickListener { item ->
                        when (item.title.toString()) {
                            getString(R.string.bookmark_management_rename) -> showFolderEditor(folder)
                            getString(R.string.bookmark_management_move) -> showMovePicker(folder.id, folder.title, folder.parentId)
                            else -> confirmDeleteFolder(folder)
                        }
                        true
                    }
                    show()
                }
            }
            setOnLongClickListener(if (showPath) null else View.OnLongClickListener {
                beginBookmarkDrag(row, folder.id)
            })
            accessibilityDelegate = if (showPath) null else bookmarkReorderAccessibilityDelegate(folder.id)
        }
    }

    private fun beginBookmarkDrag(row: View, nodeId: String): Boolean {
        // 搜索结果来自多个目录，且单项列表没有可改变的位置，两种情况都不启动排序。
        if (!search.text.isNullOrBlank() || rowsAdapter.count < 2) return false
        draggedNodeId = nodeId
        dragOriginalIds = rowsAdapter.displayedIds()
        dragPersisted = false
        lastEdgeScrollAtMs = -EDGE_SCROLL_COOLDOWN_MS
        val started = row.startDragAndDrop(
            ClipData.newPlainText("bookmark-node-id", nodeId),
            View.DragShadowBuilder(row),
            BookmarkDragToken(nodeId),
            0,
        )
        // 平台拒绝启动时不会发送 ACTION_DRAG_ENDED，必须在当前调用栈释放临时状态。
        if (!started) finishBookmarkDrag(restoreOriginal = true)
        return started
    }

    private fun handleBookmarkDrag(event: DragEvent): Boolean = when (event.action) {
        DragEvent.ACTION_DRAG_STARTED -> {
            val token = event.localState as? BookmarkDragToken
            token != null && search.text.isNullOrBlank() && rowsAdapter.indexOf(token.nodeId) >= 0
        }
        DragEvent.ACTION_DRAG_LOCATION -> {
            val token = event.localState as? BookmarkDragToken ?: return false
            maybeAutoScrollBookmarkList(event)
            val targetPosition = list.pointToPosition(event.x.toInt(), event.y.toInt())
            if (targetPosition != AdapterView.INVALID_POSITION) {
                rowsAdapter.moveAtTarget(token.nodeId, rowsAdapter.getItem(targetPosition).id)
            }
            true
        }
        DragEvent.ACTION_DROP -> {
            dragPersisted = persistDisplayedBookmarkOrder()
            true
        }
        DragEvent.ACTION_DRAG_ENDED -> {
            if (draggedNodeId != null) finishBookmarkDrag(restoreOriginal = !event.result || !dragPersisted)
            true
        }
        else -> true
    }

    private fun maybeAutoScrollBookmarkList(event: DragEvent) {
        val now = SystemClock.uptimeMillis()
        val delta = DragEdgeAutoScrollPolicy.delta(
            pointerPosition = event.y.toInt(),
            containerStart = list.paddingTop,
            containerEnd = list.height - list.paddingBottom,
            thresholdPx = dp(EDGE_SCROLL_THRESHOLD_DP),
            stepPx = dp(EDGE_SCROLL_STEP_DP),
            nowMs = now,
            lastScrollMs = lastEdgeScrollAtMs,
            cooldownMs = EDGE_SCROLL_COOLDOWN_MS,
        )
        // 小步滚动让长目录可连续跨屏拖动，同时避免 LOCATION 高频事件造成列表跳跃。
        if (delta != 0) {
            list.scrollListBy(delta)
            lastEdgeScrollAtMs = now
        }
    }

    private fun persistDisplayedBookmarkOrder(): Boolean {
        val saved = viewModel.reorderChildren(currentParentId, rowsAdapter.displayedIds())
        if (!saved) Toast.makeText(this, R.string.bookmark_management_reorder_failed, Toast.LENGTH_LONG).show()
        return saved
    }

    private fun finishBookmarkDrag(restoreOriginal: Boolean) {
        if (restoreOriginal) dragOriginalIds?.let(rowsAdapter::reorder)
        draggedNodeId = null
        dragOriginalIds = null
        dragPersisted = false
    }

    private fun bookmarkReorderAccessibilityDelegate(nodeId: String) = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            val index = rowsAdapter.indexOf(nodeId)
            if (index > 0) info.addAction(
                AccessibilityNodeInfo.AccessibilityAction(
                    MOVE_UP_ACTION_ID,
                    getString(R.string.bookmark_management_move_up),
                ),
            )
            if (index in 0 until rowsAdapter.count - 1) info.addAction(
                AccessibilityNodeInfo.AccessibilityAction(
                    MOVE_DOWN_ACTION_ID,
                    getString(R.string.bookmark_management_move_down),
                ),
            )
        }

        override fun performAccessibilityAction(host: View, action: Int, arguments: Bundle?): Boolean = when (action) {
            MOVE_UP_ACTION_ID -> moveBookmarkForAccessibility(nodeId, -1)
            MOVE_DOWN_ACTION_ID -> moveBookmarkForAccessibility(nodeId, 1)
            else -> super.performAccessibilityAction(host, action, arguments)
        }
    }

    private fun moveBookmarkForAccessibility(nodeId: String, offset: Int): Boolean {
        val currentIndex = rowsAdapter.indexOf(nodeId)
        val targetIndex = currentIndex + offset
        if (currentIndex == -1 || targetIndex !in 0 until rowsAdapter.count) return false
        val originalIds = rowsAdapter.displayedIds()
        rowsAdapter.moveAtTarget(nodeId, rowsAdapter.getItem(targetIndex).id)
        if (!persistDisplayedBookmarkOrder()) {
            rowsAdapter.reorder(originalIds)
            return false
        }
        // Adapter 重绘后按稳定 ID 归还手柄焦点，读屏不会跳回列表开头。
        list.post {
            (0 until list.childCount)
                .map(list::getChildAt)
                .firstOrNull { it.tag == nodeId }
                ?.findViewById<ImageButton>(R.id.bookmark_row_more)
                ?.requestFocus()
                ?: (0 until list.childCount)
                    .map(list::getChildAt)
                    .firstOrNull { it.tag == nodeId }
                    ?.findViewById<ImageButton>(R.id.bookmark_folder_row_more)
                    ?.requestFocus()
        }
        return true
    }

    /**
     * 虚拟根使用 null，不创建可被删除或重命名的伪节点。
     * 离开搜索时先清空查询，由 TextWatcher 复用当前快照渲染而不产生额外读取。
     * 导航不把搜索条件写入实例状态，避免恢复时拿旧查询解释新目录快照。
     * 目录切换一定触发新 generation，异步读取返回顺序不决定最终可见层级。
     */
    private fun navigateTo(parentId: String?) {
        currentParentId = parentId
        // 搜索是全树上下文；进入目录时保留查询会隐藏当前路径，因此先回到目录浏览。
        if (!search.text.isNullOrEmpty()) search.setText("")
        viewModel.navigate(parentId)
    }

    /**
     * 面包屑段独立可点，但箭头保持装饰，稳定的系统返回仍始终可回到直接父目录。
     * 仅路径容器横向滚动，标题栏和目录列表不依赖横滑才能完成返回操作。
     * 每段保持 48dp 最小高度，长路径被横向承载而不会压缩返回或新建操作。
     * 节点被并发删除时由快照查找自然截断，页面不尝试从已失效 ID 推导标题。
     */
    private fun renderBreadcrumbs() {
        breadcrumbs.removeAllViews()
        val crumbIds = buildList<String?> {
            add(null)
            var cursor = currentParentId
            val ancestors = mutableListOf<String>()
            while (cursor != null) {
                ancestors += cursor
                cursor = parentOf(cursor)
            }
            ancestors.asReversed().forEach { add(it) }
        }
        crumbIds.forEachIndexed { index, id ->
            if (index > 0) breadcrumbs.addView(TextView(this).apply {
                text = getString(R.string.bookmark_management_path_separator)
                setTextColor(themeColor(R.attr.appPrimaryColor))
                contentDescription = null
                setPadding(dp(8), 0, dp(8), 0)
            })
            breadcrumbs.addView(TextView(this).apply {
                text = when {
                    id != null -> nodeById(id)?.title.orEmpty()
                    currentParentId == null -> getString(
                        R.string.bookmark_management_path_root_count,
                        treeNodes.count { it.kind == BookmarkNodeKind.BOOKMARK },
                    )
                    else -> getString(R.string.bookmark_management_path_root)
                }
                setTextColor(themeColor(R.attr.appPrimaryColor))
                textSize = 14f
                minHeight = dp(48)
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(4), 0, dp(4), 0)
                setBackgroundResource(R.drawable.bg_toolbar_action_state)
                setOnClickListener { navigateTo(id) }
            })
        }
    }

    private fun parentOf(id: String?): String? = id?.let(::nodeById)?.parentId

    private fun nodeById(id: String): BookmarkNode? = viewModel.currentState.index.node(id)

    /**
     * 路径只由当前快照解析，节点已被并发删除时自然截断到最近可见祖先。
     * 不在此处查询仓储，保证全树搜索的一次渲染不会触发按行 I/O。
     * 这让搜索过滤、路径提示与删除确认在同一内存树上达成一致，而非混用新旧数据库结果。
     * 复杂度只随当前路径深度增长，不会因 50k 搜索结果重复读取每一个节点。
     */
    private fun pathFor(parentId: String?): String = viewModel.currentState.index.path(
        parentId, " ${getString(R.string.bookmark_management_path_separator)} ",
    )

    /**
     * 创建使用当前目录作为父级，重命名则保持原 ID 与所有子项归属不变。
     * 输入或写入失败不关闭对话框，用户可修正名称而不用重新输入。
     * 对话框成功后才刷新快照，避免在仓储拒绝重名目录时提前制造已创建的视觉错觉。
     * 保存按钮保持在系统对话框内，取消路径不会修改当前目录、搜索条件或 changed 结果。
     */
    private fun showFolderEditor(existing: BookmarkNode? = null) {
        val input = EditText(this).apply {
            hint = getString(R.string.bookmark_folder_name_hint)
            setText(existing?.title.orEmpty())
            selectAll()
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (existing == null) R.string.bookmark_folder_create_title else R.string.bookmark_folder_rename_title)
            .setView(input)
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.bookmark_save, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val title = input.text.toString().trim()
                if (title.isEmpty()) {
                    input.error = getString(R.string.bookmark_folder_name_required)
                    return@setOnClickListener
                }
                val result = if (existing == null) viewModel.createFolder(currentParentId, title)
                else viewModel.updateFolder(existing.id, title)
                result.onSuccess {
                    Toast.makeText(
                        this,
                        if (existing == null) R.string.bookmark_folder_created else R.string.bookmark_folder_renamed,
                        Toast.LENGTH_SHORT,
                    ).show()
                    dialog.dismiss()
                    loadBookmarks()
                }.onFailure {
                    input.error = getString(if (existing == null) R.string.bookmark_folder_create_failed else R.string.bookmark_folder_rename_failed)
                }
            }
        }
        dialog.show()
    }

    /**
     * 目标集在打开选择器前排除源目录及其后代，UI 与仓储的循环防护形成双重边界。
     * 根目录是 null 目标且始终可选，不把虚拟根显示为可编辑的普通文件夹。
     * 排除规则在选择前计算，使用户不会看到必然失败的循环移动选项。
     * 实际 move 仍由仓储校验，UI 快照仅改善可理解性而不是替代数据完整性约束。
     */
    private fun showMovePicker(nodeId: String, title: String, sourceParentId: String?) {
        // 候选项从同一快照构建，显示路径和循环排除规则不会因弹框期间的数据刷新而互相矛盾。
        val excluded = descendantIdsOf(nodeId) + nodeId
        val targets = listOf<BookmarkNode?>(null) + treeNodes.filter {
            it.kind == BookmarkNodeKind.FOLDER && it.id !in excluded
        }
        val labels = targets.map { target ->
            if (target == null) getString(R.string.bookmark_management_move_root)
            else pathFor(target.parentId).let { path -> if (path.isEmpty()) target.title else "$path › ${target.title}" }
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.bookmark_management_move_named, title))
            .setSingleChoiceItems(labels, -1) { dialog, index ->
                val target = targets[index]
                if (target?.id == sourceParentId || (target == null && sourceParentId == null)) {
                    Toast.makeText(this, R.string.bookmark_management_move_same_folder, Toast.LENGTH_SHORT).show()
                    return@setSingleChoiceItems
                }
                viewModel.moveNode(nodeId, target?.id)
                    .onSuccess {
                        dialog.dismiss()
                        loadBookmarks()
                    }
                    .onFailure { Toast.makeText(this, R.string.bookmark_management_move_failed, Toast.LENGTH_LONG).show() }
            }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
    }

    /**
     * 使用快照迭代收集后代，避免深层目录在 UI 预检中递归调用导致栈深度风险。
     * 该集合同时用于移动禁用和当前目录被级联删除后的安全回退。
     * 只沿目录边扩展，收藏作为叶子不进入待处理队列，计数和候选集不会额外放大。
     * 返回 Set 也避免异常树引用时重复遍历同一子目录，使确认框始终有限完成。
     */
    private fun descendantIdsOf(folderId: String): Set<String> {
        val descendants = mutableSetOf<String>()
        val pending = ArrayDeque<String>().apply { add(folderId) }
        while (pending.isNotEmpty()) {
            val parent = pending.removeFirst()
            treeNodes.filter { it.parentId == parent && it.kind == BookmarkNodeKind.FOLDER }.forEach {
                if (descendants.add(it.id)) pending.addLast(it.id)
            }
        }
        return descendants
    }

    /**
     * 目录删除固定走递归仓储入口，确认文案明确包含所有后代且取消保持为安全默认。
     * 写入成功前不移除任何可见行，失败时用户仍可看到原树并再次尝试。
     * 空目录采用普通删除措辞，非空目录才使用“删除全部”动作强调不可逆范围。
     * 若用户当前正在被删子树内浏览，成功后回退到父目录而非留下无效路径。
     */
    private fun confirmDeleteFolder(folder: BookmarkNode) {
        val contents = folderDeleteCounts(folder.id)
        val isEmpty = contents.folders == 0 && contents.bookmarks == 0
        AlertDialog.Builder(this)
            .setTitle(if (isEmpty) R.string.bookmark_management_delete_empty_folder_title else R.string.bookmark_management_delete_folder_title)
            .setMessage(
                if (isEmpty) getString(R.string.bookmark_management_delete_empty_folder_message, folder.title)
                else getString(R.string.bookmark_management_delete_folder_message, folder.title, contents.folders, contents.bookmarks),
            )
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.bookmark_management_delete_all) { _, _ ->
                viewModel.deleteFolder(folder.id)
                    .onSuccess {
                        if (currentParentId == folder.id || currentParentId in descendantIdsOf(folder.id)) {
                            currentParentId = folder.parentId
                        }
                        Toast.makeText(this, R.string.bookmark_management_folder_deleted, Toast.LENGTH_SHORT).show()
                        loadBookmarks()
                    }
                    .onFailure { Toast.makeText(this, R.string.bookmark_management_delete_folder_failed, Toast.LENGTH_LONG).show() }
            }
            .show()
            .getButton(AlertDialog.BUTTON_POSITIVE)
            .setTextColor(themeColor(android.R.attr.colorError))
    }

    /**
     * 确认框使用当前快照的真实后代数，避免把可逆的空目录和危险的级联删除说成同一种操作。
     * 计数只用于提示；真正的删除仍由仓储在事务中执行并处理并发变化。
     * 目录数不包含当前目录本身，文案中的“包含”与用户看到的后代范围一致。
     * 收藏数同时覆盖直系与任意深度后代，避免嵌套目录导致危险影响被低报。
     */
    private fun folderDeleteCounts(folderId: String): FolderDeleteCounts {
        val descendants = descendantIdsOf(folderId)
        return FolderDeleteCounts(
            folders = descendants.size,
            bookmarks = treeNodes.count {
                it.kind == BookmarkNodeKind.BOOKMARK && (it.parentId == folderId || it.parentId in descendants)
            },
        )
    }

    private data class FolderDeleteCounts(val folders: Int, val bookmarks: Int)

    private fun bindIcon(container: FrameLayout, bookmark: Bookmark) {
        val image = container.findViewById<ImageView>(R.id.bookmark_row_icon_image)
        val fallback = container.findViewById<TextView>(R.id.bookmark_row_icon_fallback)
        val bytes = bookmark.iconPath?.let(viewModel::readIcon)
        val bitmap = bytes?.let { value -> runCatching { BitmapFactory.decodeByteArray(value, 0, value.size) }.getOrNull() }
        if (bitmap != null) {
            // 位图交给 ImageView 的 CENTER_CROP；TextView background 会扭曲非方形 favicon。
            image.setImageBitmap(bitmap)
            image.visibility = View.VISIBLE
            fallback.visibility = View.GONE
            return
        }
        // 失败图标不单独参与焦点顺序；行主体已有包含标题的可读导航名称。
        image.visibility = View.GONE
        fallback.visibility = View.VISIBLE
        fallback.apply {
            val initial = bookmark.title.trim().firstOrNull()?.uppercaseChar()?.toString()
            text = initial.orEmpty()
            setTextColor(themeColor(R.attr.appPrimaryColor))
            setTypeface(typeface, Typeface.BOLD)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(themeColor(R.attr.appPrimaryContainerColor))
            }
            // 无标题时改用现有 globe 矢量，避免把任意占位字符误读为收藏标题。
            val globe = if (initial == null) getDrawable(R.drawable.ic_globe)?.apply {
                setTint(themeColor(R.attr.appPrimaryColor))
            } else null
            setCompoundDrawables(null, globe, null, null)
        }
    }

    private fun openBookmark(
        bookmark: Bookmark,
        target: BookmarkManagementContract.OpenTarget = BookmarkManagementContract.OpenTarget.CURRENT_TAB,
    ) {
        // 打开不改变收藏数据；若之前编辑过，仍一并通知 Browser 刷新内置首页。
        setResult(
            RESULT_OK,
            resultIntent(BookmarkManagementContract.Result(bookmark.url, target, changed)),
        )
        finish()
    }

    private fun showBookmarkOpenActions(bookmark: Bookmark) {
        AlertDialog.Builder(this)
            .setTitle(bookmark.title)
            .setItems(
                arrayOf(
                    getString(R.string.bookmark_copy_link),
                    getString(R.string.bookmark_open_new_tab),
                    getString(R.string.bookmark_open_new_group),
                ),
            ) { _, index ->
                when (index) {
                    0 -> copyBookmarkUrl(bookmark.url)
                    1 -> openBookmark(bookmark, BookmarkManagementContract.OpenTarget.NEW_TAB_CURRENT_GROUP)
                    2 -> openBookmark(bookmark, BookmarkManagementContract.OpenTarget.NEW_GROUP)
                }
            }
            .show()
    }

    private fun copyBookmarkUrl(url: String) {
        getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText(getString(R.string.bookmark_copy_link), url))
        Toast.makeText(this, R.string.bookmark_link_copied, Toast.LENGTH_SHORT).show()
    }

    /**
     * 新建和编辑共用一套字段校验；差异只存在于标题、重复 URL 判定和最终仓储命令。
     * 新建收藏归属当前目录，取消或校验失败都不会改变列表与 changed 状态。
     */
    private fun showEditor(existing: Bookmark? = null) {
        val content = layoutInflater.inflate(R.layout.dialog_bookmarks, null)
        val titleInput = content.findViewById<EditText>(R.id.bookmark_dialog_title_input).apply {
            setText(existing?.title.orEmpty())
        }
        val urlInput = content.findViewById<EditText>(R.id.bookmark_dialog_url_input).apply {
            setText(existing?.url.orEmpty())
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(
                if (existing == null) R.string.bookmark_management_create_title
                else R.string.bookmark_management_edit_title,
            )
            .setView(content)
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.bookmark_save, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val normalized = runCatching { HomePagePolicy.customUrl(urlInput.text.toString()).url }
                    .getOrElse { error ->
                        // 规范化在仓储之前完成，因此这里的 InvalidInput 必然可由 URL 字段修复。
                        if (BookmarkManagementEditorErrorPolicy.isUrlValidationError(error)) {
                            urlInput.error = getString(R.string.bookmark_url_invalid)
                            urlInput.requestFocus()
                        } else {
                            Toast.makeText(this, R.string.bookmark_update_failed, Toast.LENGTH_LONG).show()
                        }
                        return@setOnClickListener
                    }
                val duplicate = viewModel.findByUrl(normalized)
                    .getOrElse {
                        Toast.makeText(this, R.string.bookmark_update_failed, Toast.LENGTH_LONG).show()
                        return@setOnClickListener
                    }
                if (duplicate != null && duplicate.id != existing?.id) {
                    urlInput.error = getString(R.string.bookmark_url_already_saved)
                    urlInput.requestFocus()
                    return@setOnClickListener
                }
                val writeResult = if (existing == null) {
                    viewModel.createBookmark(currentParentId, normalized, titleInput.text.toString())
                } else {
                    viewModel.updateBookmark(
                        id = existing.id,
                        url = normalized,
                        title = titleInput.text.toString(),
                        iconPath = BookmarkIconPolicy.existingPathFor(normalized, existing),
                    )
                }
                writeResult.onSuccess {
                    Toast.makeText(
                        this,
                        if (existing == null) R.string.bookmark_added_short else R.string.bookmark_updated,
                        Toast.LENGTH_SHORT,
                    ).show()
                    dialog.dismiss()
                    loadBookmarks()
                }.onFailure {
                    // 持久化失败保留输入，并区分新建与编辑，避免用错误动词误导用户。
                    Toast.makeText(
                        this,
                        if (existing == null) R.string.bookmark_management_create_failed else R.string.bookmark_update_failed,
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
        dialog.show()
    }

    private fun confirmDelete(bookmark: Bookmark) {
        // 删除按钮的颜色在 show 后设置，保证平台 AlertDialog 的危险动作有明确视觉区分。
        AlertDialog.Builder(this)
            .setTitle(R.string.bookmark_management_delete_title)
            .setMessage(getString(R.string.bookmark_management_delete_message, bookmark.title))
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.bookmark_management_delete) { _, _ -> deleteBookmark(bookmark) }
            .show()
            .getButton(AlertDialog.BUTTON_POSITIVE)
            .setTextColor(themeColor(android.R.attr.colorError))
    }

    private fun deleteBookmark(bookmark: Bookmark) {
        // 使用稳定 ID 删除，避免 URL 作为全局唯一键时掩盖层级节点身份。
        viewModel.deleteBookmark(bookmark.id)
            .onSuccess {
                Toast.makeText(this, R.string.bookmark_removed, Toast.LENGTH_SHORT).show()
                loadBookmarks()
            }
            .onFailure { Toast.makeText(this, R.string.bookmark_update_failed, Toast.LENGTH_LONG).show() }
    }

    /**
     * 导入在专用串行线程完成解析与单事务合并，文件选择器取消不会进入本方法。
     * 完成结果由 Coordinator 暂存，页面重建后仍能消费一次 Toast，而不会插入动态结果行。
     */
    private fun importChromeBookmarks(uri: Uri) {
        if (!BookmarkTransferCoordinator.begin(BookmarkTransferCoordinator.Operation.IMPORT)) return
        renderBookmarkTransferState()
        BookmarkTransferCoordinator.execute {
            val parsedResult = runCatching {
                val bytes = contentResolver.openInputStream(uri)?.use(::readBookmarkInput)
                    ?: error("BOOKMARK_IMPORT_INPUT_OPEN")
                when (val parsed = ChromeBookmarkHtmlCodec.parseUtf8(bytes)) {
                    is ChromeBookmarkParseResult.Failure -> throw BookmarkTransferException(parsed.error)
                    is ChromeBookmarkParseResult.Success -> {
                        // 图标在导入解析阶段以有界 HTTP 并发请求，失败只保留默认图标。
                        // 文件迁移始终作用于完整收藏树，不因用户当前浏览目录而改变备份语义。
                        val draft = graph.bookmarkImportIconResolver.resolve(parsed.document.toTreeDraft())
                        val merged = graph.bookmarkRepository.mergeTree(null, draft)
                        BookmarkImportUiResult(
                            importedFolders = merged.importedFolders,
                            reusedFolders = merged.reusedFolders,
                            importedBookmarks = merged.importedBookmarks,
                            skippedDuplicates = parsed.stats.skippedDuplicateUrls + merged.skippedDuplicateUrls,
                            skippedInvalid = parsed.stats.skippedInvalidUrls + merged.skippedInvalidEntries,
                        )
                    }
                }
            }
            val transferResult: BookmarkTransferCoordinator.Result = parsedResult.fold(
                onSuccess = { summary ->
                    BookmarkTransferCoordinator.Result.Imported(
                        summary.importedFolders,
                        summary.reusedFolders,
                        summary.importedBookmarks,
                        summary.skippedDuplicates,
                        summary.skippedInvalid,
                    )
                },
                onFailure = { error ->
                    BookmarkTransferCoordinator.Result.Failed(bookmarkImportFailureKind(error))
                },
            )
            BookmarkTransferCoordinator.finish(transferResult)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (transferResult is BookmarkTransferCoordinator.Result.Imported &&
                    transferResult.importedFolders + transferResult.importedBookmarks > 0
                ) {
                    viewModel.markChanged()
                    loadBookmarks()
                }
                renderBookmarkTransferState()
            }
        }
    }

    /**
     * 导出使用一次仓储快照重建完整 Chrome HTML；打开输出流后失败才尝试删除半成品。
     * 清理失败会给出专用 Toast，避免用户误把残留目标当作有效备份。
     */
    private fun exportChromeBookmarks(uri: Uri) {
        if (!BookmarkTransferCoordinator.begin(BookmarkTransferCoordinator.Operation.EXPORT)) return
        renderBookmarkTransferState()
        BookmarkTransferCoordinator.execute {
            var outputOpened = false
            val exportResult = runCatching {
                val snapshot = graph.bookmarkRepository.snapshotTree()
                contentResolver.openOutputStream(uri)?.use { output ->
                    outputOpened = true
                    output.write(ChromeBookmarkHtmlCodec.export(snapshot.toChromeDocument()).toByteArray(Charsets.UTF_8))
                    output.flush()
                } ?: error("BOOKMARK_EXPORT_OUTPUT_OPEN")
                snapshot.nodes.count { it.kind == BookmarkNodeKind.BOOKMARK } to
                    snapshot.nodes.count { it.kind == BookmarkNodeKind.FOLDER }
            }
            val transferResult: BookmarkTransferCoordinator.Result = exportResult.fold(
                onSuccess = { (bookmarks, folders) ->
                    BookmarkTransferCoordinator.Result.Exported(bookmarks, folders)
                },
                onFailure = {
                    val cleaned = outputOpened &&
                        runCatching { contentResolver.delete(uri, null, null) > 0 }.getOrDefault(false)
                    BookmarkTransferCoordinator.Result.Failed(
                        if (!outputOpened || cleaned) BookmarkTransferCoordinator.FailureKind.EXPORT_GENERIC
                        else BookmarkTransferCoordinator.FailureKind.EXPORT_INCOMPLETE,
                    )
                },
            )
            BookmarkTransferCoordinator.finish(transferResult)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                renderBookmarkTransferState()
            }
        }
    }

    /**
     * 两个入口始终占据固定宽度；工作态只替换文本和透明度，不增删 View 或改变列表起点。
     * 最终结果通过 consumeResult 至多显示一次，返回页面不会重复弹出历史 Toast。
     */
    private fun renderBookmarkTransferState() {
        val operation = BookmarkTransferCoordinator.snapshot().working
        val working = operation != null
        bookmarkTransferImport.apply {
            isEnabled = !working
            alpha = if (working) 0.55f else 1f
            setText(
                if (operation == BookmarkTransferCoordinator.Operation.IMPORT) R.string.bookmark_transfer_importing
                else R.string.bookmark_transfer_import_short,
            )
        }
        bookmarkTransferExport.apply {
            isEnabled = !working
            alpha = if (working) 0.55f else 1f
            setText(
                if (operation == BookmarkTransferCoordinator.Operation.EXPORT) R.string.bookmark_transfer_exporting
                else R.string.bookmark_transfer_export_short,
            )
        }
        BookmarkTransferCoordinator.consumeResult()?.let(::showBookmarkTransferResult)
    }

    private fun showBookmarkTransferResult(result: BookmarkTransferCoordinator.Result) {
        val message = when (result) {
            is BookmarkTransferCoordinator.Result.Imported -> getString(
                R.string.bookmark_transfer_imported,
                result.importedFolders,
                result.reusedFolders,
                result.importedBookmarks,
                result.skippedDuplicates,
                result.skippedInvalid,
            )
            is BookmarkTransferCoordinator.Result.Exported ->
                getString(R.string.bookmark_transfer_exported, result.bookmarks, result.folders)
            is BookmarkTransferCoordinator.Result.Failed -> bookmarkTransferFailureText(result.kind)
        }
        // 结果无需用户操作且不应占据页面高度，使用系统 Toast 保持列表测量结果稳定。
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun readBookmarkInput(input: java.io.InputStream): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) return output.toByteArray()
            if (output.size() + read > ChromeBookmarkHtmlCodec.MAX_INPUT_BYTES) {
                throw BookmarkTransferException(ChromeBookmarkParseError.InputTooLarge)
            }
            output.write(buffer, 0, read)
        }
    }

    /** Codec DTO 不携带数据库类型，导入边界只转换可迁移的目录、标题、URL 与时间。 */
    private fun ChromeBookmarkDocument.toTreeDraft(): BookmarkTreeDraft = BookmarkTreeDraft(
        // 书签栏是 Chromium 的虚拟根，只在最外层展开，不会误处理嵌套同名目录。
        importRootItems().map { it.toTreeDraftEntry() },
    )

    private fun ChromeBookmarkItem.toTreeDraftEntry(): BookmarkEntryDraft = when (this) {
        is ChromeBookmarkItem.Folder -> FolderDraft(
            title,
            children.map { it.toTreeDraftEntry() },
            createdAtEpochMs = addedAtEpochMs,
        )
        is ChromeBookmarkItem.Bookmark -> BookmarkDraft(
            url,
            title,
            createdAtEpochMs = addedAtEpochMs,
        )
    }

    /** 导出不写入本地图标路径，避免把应用私有文件引用泄漏到共享 HTML。 */
    private fun com.leapsea.aibrowser.domain.bookmarks.BookmarkTreeSnapshot.toChromeDocument(): ChromeBookmarkDocument {
        val childrenByParent = nodes.groupBy { it.parentId }
        fun entries(parentId: String?): List<ChromeBookmarkItem> = childrenByParent[parentId].orEmpty().mapNotNull { node ->
            when (node.kind) {
                BookmarkNodeKind.FOLDER -> ChromeBookmarkItem.Folder(node.title, entries(node.id), node.createdAtEpochMs)
                BookmarkNodeKind.BOOKMARK -> node.url?.let { ChromeBookmarkItem.Bookmark(node.title, it, node.createdAtEpochMs) }
            }
        }
        return ChromeBookmarkDocument(entries(null))
    }

    private fun bookmarkImportFailureKind(error: Throwable): BookmarkTransferCoordinator.FailureKind =
        when ((error as? BookmarkTransferException)?.reason) {
            ChromeBookmarkParseError.InputTooLarge -> BookmarkTransferCoordinator.FailureKind.INPUT_TOO_LARGE
            ChromeBookmarkParseError.NodeLimitExceeded -> BookmarkTransferCoordinator.FailureKind.NODE_LIMIT
            ChromeBookmarkParseError.DepthTooLarge -> BookmarkTransferCoordinator.FailureKind.DEPTH_LIMIT
            else -> BookmarkTransferCoordinator.FailureKind.IMPORT_GENERIC
        }

    private fun bookmarkTransferFailureText(kind: BookmarkTransferCoordinator.FailureKind): String = when (kind) {
        BookmarkTransferCoordinator.FailureKind.INPUT_TOO_LARGE -> getString(R.string.bookmark_transfer_input_too_large)
        BookmarkTransferCoordinator.FailureKind.NODE_LIMIT -> getString(R.string.bookmark_transfer_node_limit)
        BookmarkTransferCoordinator.FailureKind.DEPTH_LIMIT -> getString(R.string.bookmark_transfer_depth_limit)
        BookmarkTransferCoordinator.FailureKind.EXPORT_INCOMPLETE -> getString(R.string.bookmark_transfer_export_incomplete)
        BookmarkTransferCoordinator.FailureKind.EXPORT_GENERIC -> getString(R.string.bookmark_transfer_export_failed)
        BookmarkTransferCoordinator.FailureKind.IMPORT_GENERIC -> getString(R.string.bookmark_transfer_import_failed)
    }

    // 时间戳避免重复备份时无意覆盖刚导出的文档。
    private fun bookmarkExportFileName(): String =
        "bookmarks_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.html"

    private data class BookmarkImportUiResult(
        val importedFolders: Int,
        val reusedFolders: Int,
        val importedBookmarks: Int,
        val skippedDuplicates: Int,
        val skippedInvalid: Int,
    )

    private class BookmarkTransferException(val reason: ChromeBookmarkParseError) : RuntimeException()

    /** localState 不暴露 URL 或标题，平台拖放会话只携带当前页面可验证的稳定 ID。 */
    private data class BookmarkDragToken(val nodeId: String)

    private fun finishWithResult() {
        // 返回不带 URL 的变更结果仍是有效结果，Browser 据此刷新所有已打开的内置首页。
        if (changed) setResult(RESULT_OK, resultIntent(BookmarkManagementContract.Result(changed = true)))
        else setResult(RESULT_CANCELED)
        finish()
    }

    private fun resultIntent(result: BookmarkManagementContract.Result): Intent = Intent().apply {
        // Intent 仅在边界层编码，纯 contract 才能在 JVM 单测中验证而无需 Android 桩。
        result.openUrl?.let { putExtra(BookmarkManagementContract.EXTRA_OPEN_URL, it) }
        putExtra(BookmarkManagementContract.EXTRA_OPEN_TARGET, result.openTarget.name)
        putExtra(BookmarkManagementContract.EXTRA_CHANGED, result.changed)
    }

    private fun showState(titleRes: Int, detailRes: Int? = null) {
        // 主副文案分开渲染，空态、搜索空态和读取错误不会再共享模糊的单行提示。
        state.setText(titleRes)
        state.visibility = View.VISIBLE
        stateDetail.visibility = if (detailRes == null) View.GONE else View.VISIBLE
        detailRes?.let(stateDetail::setText)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val MOVE_UP_ACTION_ID = 0x01030011
        const val MOVE_DOWN_ACTION_ID = 0x01030012
        const val EDGE_SCROLL_THRESHOLD_DP = 64
        const val EDGE_SCROLL_STEP_DP = 24
        const val EDGE_SCROLL_COOLDOWN_MS = 80L
    }
}
