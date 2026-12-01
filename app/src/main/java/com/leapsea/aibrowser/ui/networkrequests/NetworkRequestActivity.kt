package com.leapsea.aibrowser.ui.networkrequests

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import androidx.activity.viewModels
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.appGraph
import com.leapsea.aibrowser.domain.networkrequests.NetworkRequestRecord
import com.leapsea.aibrowser.domain.networkrequests.NetworkResourceType
import com.leapsea.aibrowser.ui.base.BaseChildActivity
import com.leapsea.aibrowser.ui.base.ScreenViewModelFactory
import java.net.URI
import java.util.Locale

/**
 * 展示启动时指定 Tab 的网络日志。
 *
 * Activity 不通过 Intent 传递 URL；列表、详情和查看页都以 Tab 与记录 ID 查询审计仓库。
 * 点击进入详情（请求参数、请求/响应头、正文）；长按弹出拦截、下载等快捷操作。
 * 顶部开关只控制本 Tab 的“记录响应”：开启后浏览器才以安全约束接管 GET 并同流缓存正文。
 * 规则在返回浏览器后与插件、订阅规则一起重建，不直接触碰活跃 WebView。
 */
class NetworkRequestActivity : BaseChildActivity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var tabId: String
    private val viewModel: NetworkRequestViewModel by viewModels {
        ScreenViewModelFactory {
            NetworkRequestViewModel(tabId, appGraph.networkRequestRepository)
        }
    }
    private lateinit var search: EditText
    private lateinit var list: ListView
    private lateinit var empty: TextView
    private lateinit var adapter: RequestAdapter
    private lateinit var actions: NetworkRequestActions
    private var latestState = NetworkRequestUiState()
    // WebView 资源回调会持续追加 URL，轻量轮询仅刷新当前 Activity 的内存列表。
    private val refreshTask = object : Runnable {
        override fun run() {
            viewModel.refresh()
            handler.postDelayed(this, REFRESH_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tabId = intent.getStringExtra(EXTRA_TAB_ID).orEmpty()
        if (tabId.isBlank()) {
            finish()
            return
        }
        setChildContentView(R.layout.activity_network_requests, R.string.network_requests_title)
        search = findViewById(R.id.network_requests_search)
        list = findViewById(R.id.network_requests_list)
        empty = findViewById(R.id.network_requests_empty)
        adapter = RequestAdapter()
        actions = NetworkRequestActions(this, tabId) { adapter.notifyDataSetChanged() }
        list.adapter = adapter
        list.emptyView = empty
        // 输入仅重新投影当前 Tab 的内存记录，不触发轮询或读取响应正文。
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(text: Editable?) = viewModel.setQuery(text?.toString().orEmpty())
        })
        list.setOnItemClickListener { _, _, position, _ ->
            latestState.visibleRecords.getOrNull(position)?.let(::openDetail)
        }
        // 长按直达拦截/下载，不必先进入详情页。
        list.setOnItemLongClickListener { _, _, position, _ ->
            latestState.visibleRecords.getOrNull(position)?.let(actions::showQuickActions) != null
        }
        setChildTextAction(R.string.network_requests_clear) {
            viewModel.clear()
        }
        NetworkRequestFilter.entries.forEach { filter -> bindFilter(filter.viewId, filter) }
        viewModel.state.observe(this, ::render)
        viewModel.refresh()
    }

    override fun onStart() {
        super.onStart()
        // 只在界面可见期间轮询，避免子 Activity 进入后继续占用主线程。
        handler.post(refreshTask)
    }

    override fun onResume() {
        super.onResume()
        // 规则管理页可能删除或停用项，返回后立即重绘列表标记。
        actions.refreshRuleSnapshot()
        adapter.notifyDataSetChanged()
    }

    override fun onStop() {
        // 移除的是同一 Runnable 实例，避免返回页面后叠加多条轮询链。
        handler.removeCallbacks(refreshTask)
        super.onStop()
    }

    private fun bindFilter(viewId: Int, target: NetworkRequestFilter) {
        // 过滤只改变本地投影，不清理对应 Tab 的原始审计记录。
        findViewById<android.widget.Button>(viewId).setOnClickListener {
            viewModel.selectFilter(target)
        }
    }

    private fun renderFilterButtons() {
        // 选中态交给圆角状态资源处理，按压和键盘焦点不再被运行时单色 tint 覆盖。
        val selectedText = resolveColor(com.leapsea.aibrowser.R.attr.appPrimaryColor)
        NetworkRequestFilter.entries.forEach { item ->
            findViewById<android.widget.Button>(item.viewId).apply {
                val selected = item == latestState.filter
                isSelected = selected
                setTextColor(if (selected) selectedText else getColor(R.color.text_primary))
            }
        }
    }

    private fun render(state: NetworkRequestUiState) {
        // Activity 只负责将状态投影到现有 View，筛选和数量均由 ViewModel 给出。
        // ViewModel 提交的不可变快照同时驱动列表、计数与筛选选中态。
        latestState = state
        adapter.submit(state.visibleRecords)
        setChildSubtitle(getString(R.string.network_requests_count, state.visibleRecords.size, state.allRecords.size))
        renderFilterButtons()
        // 无记录、关键词无匹配和类型无匹配分别给出可行动的提示。
        empty.text = if (state.allRecords.isEmpty()) {
            getString(R.string.network_requests_empty)
        } else if (state.query.isNotBlank()) {
            getString(R.string.network_requests_search_empty)
        } else {
            getString(R.string.network_requests_filter_empty)
        }
    }

    /** 时间只标记资源被观测的时刻，缓存状态不占用列表视觉层级。 */
    private fun formatTime(record: NetworkRequestRecord): String =
        DateFormat.format(REQUEST_TIME_PATTERN, record.capturedAtEpochMs).toString()

    /** 优先展示可识别的资源扩展名，无扩展名时才回退到类型缩写。 */
    private fun formatTypeBadge(record: NetworkRequestRecord): String {
        val extension = runCatching { URI(record.url).path }.getOrNull().orEmpty()
            .substringAfterLast('/', "")
            .substringAfterLast('.', "")
            .lowercase(Locale.ROOT)
            .takeIf { it.length in 1..MAX_BADGE_EXTENSION_LENGTH && it.all(Char::isLetterOrDigit) }
        return when (record.resourceType) {
            NetworkResourceType.DOCUMENT -> extension.takeIf { it in DOCUMENT_EXTENSIONS } ?: "html"
            NetworkResourceType.SCRIPT -> extension.takeIf { it in SCRIPT_EXTENSIONS } ?: "js"
            NetworkResourceType.STYLESHEET -> "css"
            NetworkResourceType.IMAGE -> extension ?: "img"
            NetworkResourceType.FONT -> extension ?: "font"
            NetworkResourceType.AUDIO -> extension ?: "audio"
            NetworkResourceType.VIDEO -> extension ?: "video"
            NetworkResourceType.PLAYLIST -> "m3u8"
            NetworkResourceType.XHR -> "xhr"
            NetworkResourceType.OTHER -> extension ?: "other"
        }
    }

    private inner class RequestAdapter : BaseAdapter() {
        // Adapter 只保留当前过滤后快照，不跨 Tab 共享可变集合。
        private var records: List<NetworkRequestRecord> = emptyList()

        fun submit(next: List<NetworkRequestRecord>) {
            records = next
            notifyDataSetChanged()
        }

        override fun getCount(): Int = records.size

        override fun getItem(position: Int): NetworkRequestRecord = records[position]

        override fun getItemId(position: Int): Long = records[position].id

        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            // 复用行视图时完整重新绑定时间、类型和 URL，防止旧 Tab 内容残留。
            val row = recycled ?: layoutInflater.inflate(R.layout.item_network_request, parent, false)
            val record = getItem(position)
            row.findViewById<TextView>(R.id.network_request_meta).text = requestMeta(record)
            row.findViewById<TextView>(R.id.network_request_type).text = formatTypeBadge(record)
            row.findViewById<TextView>(R.id.network_request_url).text = record.url
            return row
        }
    }

    private fun requestMeta(record: NetworkRequestRecord): String {
        val stateLabel = when {
            record.blockedBy == null -> null
            actions.isUrlAllowed(record.url) -> getString(R.string.network_request_unblocked_badge)
            else -> getString(R.string.network_request_blocked_badge)
        }
        // 非 GET 方法直接显示在时间后，便于区分接口请求。
        val parts = listOfNotNull(
            formatTime(record),
            record.method.takeIf { it != "GET" },
            stateLabel,
        )
        return parts.joinToString(" · ")
    }


    /** 详情页同样以一次性键定位记录，Intent 只携带 Tab ID 与记录 ID。 */
    private fun openDetail(record: NetworkRequestRecord) {
        startActivity(
            Intent(this, NetworkRequestDetailActivity::class.java)
                .putExtra(NetworkRequestDetailActivity.EXTRA_TAB_ID, tabId)
                .putExtra(NetworkRequestDetailActivity.EXTRA_REQUEST_ID, record.id),
        )
    }

    private fun resolveColor(attribute: Int): Int {
        // 颜色由当前 Activity Theme 解析，不把某个主色值固化在审计页。
        val value = TypedValue()
        theme.resolveAttribute(attribute, value, true)
        return value.data
    }

    private val NetworkRequestFilter.viewId: Int
        get() = when (this) {
            NetworkRequestFilter.ALL -> R.id.network_filter_all
            NetworkRequestFilter.DOCUMENT -> R.id.network_filter_document
            NetworkRequestFilter.SCRIPT -> R.id.network_filter_script
            NetworkRequestFilter.STYLE -> R.id.network_filter_style
            NetworkRequestFilter.IMAGE -> R.id.network_filter_image
            NetworkRequestFilter.XHR -> R.id.network_filter_xhr
            NetworkRequestFilter.AUDIO -> R.id.network_filter_audio
            NetworkRequestFilter.VIDEO -> R.id.network_filter_video
        }

    companion object {
        const val EXTRA_TAB_ID = "network_request_tab_id"
        private const val REFRESH_INTERVAL_MS = 500L
        private const val REQUEST_TIME_PATTERN = "HH:mm:ss"
        private const val MAX_BADGE_EXTENSION_LENGTH = 5
        private val DOCUMENT_EXTENSIONS = setOf("html", "htm", "xhtml")
        private val SCRIPT_EXTENSIONS = setOf("js", "mjs", "cjs")
    }
}
