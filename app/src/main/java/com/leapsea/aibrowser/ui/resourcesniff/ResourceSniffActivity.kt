package com.leapsea.aibrowser.ui.resourcesniff

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.Switch
import android.widget.TextView
import androidx.activity.viewModels
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.appGraph
import com.leapsea.aibrowser.domain.resourcesniff.SniffFormatCategory
import com.leapsea.aibrowser.domain.resourcesniff.SniffedResource
import com.leapsea.aibrowser.ui.base.BaseChildActivity
import com.leapsea.aibrowser.ui.base.ScreenViewModelFactory
import com.leapsea.aibrowser.ui.downloads.PendingDownloadUrlCoordinator

/**
 * 资源嗅探页：只作用于打开本页时所在的 Tab。
 *
 * 开关默认关闭；开启后该 Tab 后续加载的音频、视频、文档与 PDF 资源会出现在列表中，
 * 地址栏同时显示嗅探图标。点击资源直接交给下载器，请求头沿用页面当时的快照，
 * Cookie 在点击这一刻按 Tab 的 Profile 读取。
 */
class ResourceSniffActivity : BaseChildActivity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var tabId: String
    private val viewModel: ResourceSniffViewModel by viewModels {
        ScreenViewModelFactory {
            ResourceSniffViewModel(tabId, appGraph.resourceSniffRepository, appGraph.resourceSniffFilterRepository)
        }
    }
    private lateinit var enabledSwitch: Switch
    private lateinit var empty: TextView
    private lateinit var adapter: ResourceAdapter
    private var latestState = ResourceSniffUiState()
    // 程序投影开关状态时置位，避免监听器把投影当成用户操作再次写入仓库。
    private var bindingSwitch = false
    // 资源由 WebView 网络线程持续追加，可见期间轻量轮询内存快照。
    private val refreshTask = object : Runnable {
        override fun run() {
            viewModel.refresh()
            handler.postDelayed(this, REFRESH_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 没有来源 Tab 时无法确定嗅探作用范围，直接关闭而不是退化为全局开关。
        tabId = intent.getStringExtra(EXTRA_TAB_ID).orEmpty()
        if (tabId.isBlank()) {
            finish()
            return
        }
        setChildContentView(R.layout.activity_resource_sniff, R.string.resource_sniff_title)
        enabledSwitch = findViewById(R.id.resource_sniff_switch)
        empty = findViewById(R.id.resource_sniff_empty)
        adapter = ResourceAdapter()
        val list = findViewById<ListView>(R.id.resource_sniff_list)
        list.adapter = adapter
        list.emptyView = empty
        // 点按即交给下载器；下载页自身会弹出文件名与目录确认，这里不再额外确认。
        list.setOnItemClickListener { _, _, position, _ ->
            latestState.visibleResources.getOrNull(position)?.let(::download)
        }
        enabledSwitch.setOnCheckedChangeListener { _, checked ->
            if (!bindingSwitch) viewModel.setEnabled(checked)
        }
        // 整行可点，扩大开关的触控面积。
        findViewById<View>(R.id.resource_sniff_switch_row).setOnClickListener { enabledSwitch.toggle() }
        // 格式按钮是多选开关，选中态由 render 统一投影。
        SniffFormatCategory.entries.forEach { category ->
            findViewById<Button>(category.viewId).setOnClickListener { viewModel.toggleCategory(category) }
        }
        // 清空只移除已发现的资源，不改变嗅探开关。
        setChildTextAction(R.string.network_requests_clear) { viewModel.clear() }
        viewModel.state.observe(this, ::render)
        viewModel.refresh()
    }

    override fun onStart() {
        super.onStart()
        // 只在页面可见期间轮询，离开后不占用主线程。
        handler.post(refreshTask)
    }

    override fun onStop() {
        // 移除同一 Runnable 实例，返回页面后不会叠加多条轮询链。
        handler.removeCallbacks(refreshTask)
        super.onStop()
    }

    private fun render(state: ResourceSniffUiState) {
        latestState = state
        bindingSwitch = true
        enabledSwitch.isChecked = state.enabled
        bindingSwitch = false
        adapter.submit(state.visibleResources)
        setChildSubtitle(
            getString(R.string.network_requests_count, state.visibleResources.size, state.allResources.size),
        )
        // 选中态交给圆角状态资源绘制背景，文字色跟随主题主色。
        val selectedText = resolveColor(R.attr.appPrimaryColor)
        SniffFormatCategory.entries.forEach { category ->
            findViewById<Button>(category.viewId).apply {
                val selected = category in state.filter.categories
                isSelected = selected
                setTextColor(if (selected) selectedText else getColor(R.color.text_primary))
            }
        }
        // 空列表按“未开启 / 未选格式 / 已开启但未发现”给出可行动的提示。
        empty.setText(
            when {
                state.allResources.isEmpty() && !state.enabled -> R.string.resource_sniff_empty_disabled
                state.filter.categories.isEmpty() -> R.string.resource_sniff_empty_no_category
                state.allResources.isEmpty() -> R.string.resource_sniff_empty_waiting
                else -> R.string.resource_sniff_empty_filtered
            },
        )
    }

    /** Cookie 在此刻按 Tab Profile 读取，下载任务拿到的是点击时的会话快照。 */
    private fun download(resource: SniffedResource) {
        PendingDownloadUrlCoordinator.launch(
            context = this,
            url = resource.url,
            requestHeaders = appGraph.resourceSniffRepository.requestHeadersForDownload(tabId, resource.id),
        )
    }

    /** 颜色从当前主题解析，不把某个主色值固化在页面中。 */
    private fun resolveColor(attribute: Int): Int {
        val value = TypedValue()
        theme.resolveAttribute(attribute, value, true)
        return value.data
    }

    /** Adapter 只持有当前筛选后的不可变快照，不跨 Tab 共享集合。 */
    private inner class ResourceAdapter : BaseAdapter() {
        private var resources: List<SniffedResource> = emptyList()

        fun submit(next: List<SniffedResource>) {
            resources = next
            notifyDataSetChanged()
        }

        override fun getCount(): Int = resources.size

        override fun getItem(position: Int): SniffedResource = resources[position]

        override fun getItemId(position: Int): Long = resources[position].id

        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            // 复用网络日志的行布局；每次绑定都完整覆盖三个字段，避免复用残留。
            val row = recycled ?: layoutInflater.inflate(R.layout.item_network_request, parent, false)
            val resource = getItem(position)
            val categoryLabel = getString(resource.category.labelRes)
            row.findViewById<TextView>(R.id.network_request_meta).text = getString(
                R.string.resource_sniff_item_meta,
                DateFormat.format(TIME_PATTERN, resource.capturedAtEpochMs),
                categoryLabel,
            )
            row.findViewById<TextView>(R.id.network_request_type).text = resource.extension ?: categoryLabel
            row.findViewById<TextView>(R.id.network_request_url).text = resource.url
            row.contentDescription = getString(R.string.resource_sniff_item_description, categoryLabel, resource.url)
            return row
        }
    }

    // 枚举到资源 ID 的映射集中在页面内，领域层不依赖 Android 资源。
    private val SniffFormatCategory.viewId: Int
        get() = when (this) {
            SniffFormatCategory.AUDIO -> R.id.resource_sniff_filter_audio
            SniffFormatCategory.VIDEO -> R.id.resource_sniff_filter_video
            SniffFormatCategory.DOCUMENT -> R.id.resource_sniff_filter_document
            SniffFormatCategory.PDF -> R.id.resource_sniff_filter_pdf
        }

    private val SniffFormatCategory.labelRes: Int
        get() = when (this) {
            SniffFormatCategory.AUDIO -> R.string.resource_sniff_category_audio
            SniffFormatCategory.VIDEO -> R.string.resource_sniff_category_video
            SniffFormatCategory.DOCUMENT -> R.string.resource_sniff_category_document
            SniffFormatCategory.PDF -> R.string.resource_sniff_category_pdf
        }

    companion object {
        const val EXTRA_TAB_ID = "resource_sniff_tab_id"
        private const val REFRESH_INTERVAL_MS = 500L
        private const val TIME_PATTERN = "HH:mm:ss"
    }
}
