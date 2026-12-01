package com.leapsea.aibrowser.ui.networkrequests

import android.os.Bundle
import android.text.format.DateFormat
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.viewModels
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.appGraph
import com.leapsea.aibrowser.domain.networkrequests.NetworkRequestDetail
import com.leapsea.aibrowser.ui.base.BaseChildActivity
import com.leapsea.aibrowser.ui.base.ScreenViewModelFactory

/**
 * 单条网络请求详情：上方可滚动区域展示概览（URL、请求方式、类型、时间、拦截标记）、请求参数与请求头，
 * 下方固定操作栏提供复制详情、下载与资源操作。
 *
 * 网络日志只记录 URL、请求方式与请求头，不展示状态码、响应头或正文，也不提供重新获取。
 * Intent 只携带 Tab ID 与进程内记录 ID，不携带 URL；记录被清理或进程重建后显示“已清理”。
 */
class NetworkRequestDetailActivity : BaseChildActivity() {
    private lateinit var tabId: String
    private var requestId: Long = INVALID_REQUEST_ID
    private val viewModel: NetworkRequestDetailViewModel by viewModels {
        ScreenViewModelFactory {
            NetworkRequestDetailViewModel(
                tabId = tabId,
                requestId = requestId,
                repository = appGraph.networkRequestRepository,
            )
        }
    }
    private lateinit var actions: NetworkRequestActions
    private lateinit var progress: ProgressBar
    private lateinit var missing: TextView
    private lateinit var content: View
    private lateinit var download: Button
    private lateinit var url: TextView
    private lateinit var meta: TextView
    private lateinit var query: TextView
    private lateinit var requestHeaders: TextView
    // 按钮回调使用最近一次详情，避免在点击时重新查询仓库。
    private var latestDetail: NetworkRequestDetail? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 缺少任一键说明入口错误，直接结束而不是展示空白详情。
        tabId = intent.getStringExtra(EXTRA_TAB_ID).orEmpty()
        requestId = intent.getLongExtra(EXTRA_REQUEST_ID, INVALID_REQUEST_ID)
        if (tabId.isBlank() || requestId == INVALID_REQUEST_ID) {
            finish()
            return
        }
        setChildContentView(R.layout.activity_network_request_detail, R.string.network_request_detail_title)
        // 规则变化后重新投影，拦截标记与按钮可用性随之更新。
        actions = NetworkRequestActions(this, tabId) { viewModel.load() }
        progress = findViewById(R.id.network_detail_progress)
        missing = findViewById(R.id.network_detail_missing)
        content = findViewById(R.id.network_detail_content)
        url = findViewById(R.id.network_detail_url)
        meta = findViewById(R.id.network_detail_meta)
        query = findViewById(R.id.network_detail_query)
        requestHeaders = findViewById(R.id.network_detail_request_headers)
        findViewById<Button>(R.id.network_detail_copy).setOnClickListener { copyDetail() }
        // 下载带上该请求当时的 Referer、UA，以及点击此刻读取的 Cookie，只属于新建的这个任务。
        download = findViewById(R.id.network_detail_download)
        download.setOnClickListener { latestDetail?.record?.let(actions::downloadResource) }
        // 资源操作复用列表长按菜单（拦截、复制等），下载已在底部栏独立提供。
        findViewById<Button>(R.id.network_detail_more).setOnClickListener {
            latestDetail?.record?.let { actions.showQuickActions(it, includeDownload = false) }
        }
        viewModel.state.observe(this, ::render)
        // 每次创建都重新投影：进程重建后的新 ViewModel 也能立即得到 Missing 或最新详情。
        viewModel.load()
    }

    override fun onResume() {
        super.onResume()
        // 规则管理页返回后重新读取拦截标记；ViewModel 已有状态时只做一次轻量查询。
        if (::actions.isInitialized) actions.refreshRuleSnapshot()
    }

    private fun render(state: NetworkRequestDetailState) {
        // 三种状态互斥显示：加载、已清理、内容。
        progress.visibility = if (state is NetworkRequestDetailState.Loading) View.VISIBLE else View.GONE
        missing.visibility = if (state is NetworkRequestDetailState.Missing) View.VISIBLE else View.GONE
        content.visibility = if (state is NetworkRequestDetailState.Content) View.VISIBLE else View.GONE
        // 非内容态只切换可见性，保留上一次填充的文本不做清理。
        if (state !is NetworkRequestDetailState.Content) return
        val detail = state.detail
        latestDetail = detail
        val record = detail.record
        url.text = record.url
        // 概览按请求方式、类型、时间、拦截标记依次排列；状态码与 MIME 属于响应信息，不再展示。
        meta.text = listOfNotNull(
            record.method,
            record.resourceType.name.lowercase(),
            DateFormat.format(DETAIL_TIME_PATTERN, record.capturedAtEpochMs).toString(),
            record.blockedBy?.let { getString(R.string.network_request_blocked_badge) },
        ).joinToString(" · ")
        // 被拦截的请求不允许下载；规则变化后重新投影时同步按钮状态。
        download.isEnabled = actions.canDownload(record)
        // 参数与 Header 均为仓库给出的脱敏快照，界面不再二次处理。
        query.text = formatPairs(detail.queryParameters, R.string.network_request_no_query)
        requestHeaders.text = formatPairs(detail.requestHeaders, R.string.network_request_no_request_headers)
    }

    private fun formatPairs(pairs: List<Pair<String, String>>, emptyRes: Int): String =
        // 每行 “名称: 值”，与浏览器开发者工具的展示习惯一致。
        if (pairs.isEmpty()) getString(emptyRes) else pairs.joinToString("\n") { (name, value) -> "$name: $value" }

    /** 复制内容与界面一致：Header 已脱敏，不包含 Cookie 或 Authorization 原值。 */
    private fun copyDetail() {
        val detail = latestDetail ?: return
        // 复制文本与界面完全一致，便于粘贴到问题报告中。
        val text = buildString {
            appendLine(url.text)
            appendLine(meta.text)
            appendLine()
            appendLine(getString(R.string.network_request_query_parameters))
            appendLine(query.text)
            appendLine()
            appendLine(getString(R.string.network_request_request_headers))
            append(requestHeaders.text)
        }
        actions.copyText(detail.record.url, text, R.string.network_request_detail_copied)
    }

    companion object {
        const val EXTRA_TAB_ID = "network_request_detail_tab_id"
        const val EXTRA_REQUEST_ID = "network_request_detail_request_id"
        // 记录 ID 由仓库自增且从 1 开始，-1 可安全表示缺失。
        private const val INVALID_REQUEST_ID = -1L
        private const val DETAIL_TIME_PATTERN = "HH:mm:ss"
    }
}
