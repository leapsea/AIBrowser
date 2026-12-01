package com.leapsea.aibrowser.ui.adblock

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.text.InputType
import android.text.format.DateFormat
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.viewModels
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.appGraph
import com.leapsea.aibrowser.domain.adblock.AdBlockSubscription
import com.leapsea.aibrowser.domain.adblock.AdBlockSubscriptionError
import com.leapsea.aibrowser.domain.plugin.PluginCapability
import com.leapsea.aibrowser.ui.base.BaseChildActivity
import com.leapsea.aibrowser.ui.base.ScreenViewModelFactory

/**
 * Adblock Plus / EasyList 兼容订阅源管理页。
 *
 * 只负责把 [AdBlockSubscriptionViewModel] 的不可变状态投影到列表与对话框；
 * 规则在返回浏览器后由进程级快照提供者按修订号重新编译，不直接触碰活跃 WebView。
 */
class AdBlockSubscriptionActivity : BaseChildActivity() {
    private val viewModel: AdBlockSubscriptionViewModel by viewModels {
        ScreenViewModelFactory {
            // 依赖在工厂内一次性取自 AppGraph，ViewModel 只拿到接口与函数，不持有 Context。
            val graph = appGraph
            AdBlockSubscriptionViewModel(
                repository = graph.adBlockSubscriptionRepository,
                update = graph.adBlockSubscriptionUpdater::update,
                // 总开关沿用设置页“广告过滤”：网络过滤插件全部启用才视为开启。
                filteringEnabled = {
                    val ids = graph.pluginRegistry.withCapability(PluginCapability.NETWORK_FILTER).map { it.manifest.id }
                    val enabled = graph.pluginEnablementRepository.enabledPluginIds()
                    ids.isNotEmpty() && ids.all(enabled::contains)
                },
            )
        }
    }
    // 列表、提示与按钮只在 onCreate 绑定一次，之后全部由 render 投影。
    private lateinit var adapter: SubscriptionAdapter
    private lateinit var filteringOff: TextView
    private lateinit var updateAll: Button
    // Adapter 直接读取最近一次状态，避免维护第二份可变列表。
    private var latestState = AdBlockSubscriptionUiState()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setChildContentView(R.layout.activity_ad_block_subscriptions, R.string.ad_block_subscriptions_title)
        // 添加入口放在标题栏，列表为空时同样可达。
        setChildTextAction(R.string.ad_block_subscription_add) { showAddDialog() }
        filteringOff = findViewById(R.id.ad_block_subscriptions_filtering_off)
        updateAll = findViewById(R.id.ad_block_subscriptions_update_all)
        // 全部更新串行执行，按钮在任一订阅更新期间禁用。
        updateAll.setOnClickListener { viewModel.updateAll() }
        val list = findViewById<ListView>(R.id.ad_block_subscriptions_list)
        adapter = SubscriptionAdapter()
        list.adapter = adapter
        // 空列表提示同时说明如何添加，避免用户误以为功能不可用。
        list.emptyView = findViewById(R.id.ad_block_subscriptions_empty)
        list.setOnItemClickListener { _, _, position, _ ->
            latestState.subscriptions.getOrNull(position)?.let(::showSubscriptionActions)
        }
        // 状态观察绑定 Activity 生命周期，重建后立即收到最后一份状态。
        viewModel.state.observe(this, ::render)
    }

    override fun onResume() {
        super.onResume()
        // 设置页可能刚切换广告过滤总开关，返回时重新投影提示。
        viewModel.load()
    }

    private fun render(state: AdBlockSubscriptionUiState) {
        // 先保存状态再通知 Adapter，getView 读取到的总是新快照。
        latestState = state
        adapter.notifyDataSetChanged()
        // 只有加载完成后才判断总开关，避免首帧闪现关闭提示。
        filteringOff.visibility = if (state.loaded && !state.filteringEnabled) View.VISIBLE else View.GONE
        updateAll.isEnabled = state.subscriptions.isNotEmpty() && state.updatingIds.isEmpty()
        // 一次性提示展示后立刻消费，配置变更重建时不会重复弹出。
        state.message?.let { message ->
            Toast.makeText(this, messageText(message), Toast.LENGTH_SHORT).show()
            viewModel.consumeMessage()
        }
    }

    // 受控枚举到字符串资源的映射集中在界面层，ViewModel 不依赖资源 ID。
    private fun messageText(message: AdBlockSubscriptionMessage): Int = when (message) {
        AdBlockSubscriptionMessage.ADDED -> R.string.ad_block_subscription_added
        AdBlockSubscriptionMessage.ADDED_UPDATE_FAILED -> R.string.ad_block_subscription_added_update_failed
        AdBlockSubscriptionMessage.DUPLICATE -> R.string.ad_block_subscription_duplicate
        AdBlockSubscriptionMessage.INVALID_URL -> R.string.ad_block_subscription_invalid_url
        AdBlockSubscriptionMessage.UPDATED -> R.string.ad_block_subscription_updated
        AdBlockSubscriptionMessage.UPDATE_FAILED -> R.string.ad_block_subscription_update_failed
        AdBlockSubscriptionMessage.STORAGE_FAILED -> R.string.ad_block_subscription_error_storage
    }

    /** 添加入口：未添加的常用列表在前，最后是自定义地址。 */
    private fun showAddDialog() {
        // 已添加的预设不再出现在菜单中，重复添加由仓储再兜底一次。
        val presets = viewModel.availablePresets()
        val labels = presets.map { preset ->
            if (preset.recommended) getString(R.string.ad_block_subscription_recommended, preset.name) else preset.name
        } + getString(R.string.ad_block_subscription_custom)
        AlertDialog.Builder(this)
            .setTitle(R.string.ad_block_subscription_add_title)
            // 最后一项是自定义地址，索引超出预设范围即进入自定义对话框。
            .setItems(labels.toTypedArray()) { _, index ->
                presets.getOrNull(index)?.let(viewModel::addPreset) ?: showCustomDialog()
            }
            .show()
    }

    private fun showCustomDialog() {
        // 对话框内边距按 dp 换算，适配不同屏幕密度。
        val padding = (resources.displayMetrics.density * DIALOG_PADDING_DP).toInt()
        // URL 输入使用 URI 键盘；校验与规范化由 ViewModel 统一完成。
        val urlInput = EditText(this).apply {
            hint = getString(R.string.ad_block_subscription_url_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
        }
        // 名称可留空，留空时回退为列表标题或主机名。
        val nameInput = EditText(this).apply {
            hint = getString(R.string.ad_block_subscription_name_hint)
            isSingleLine = true
        }
        // 两个输入框纵向排列，无需额外布局文件。
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding / 2, padding, 0)
            addView(urlInput)
            addView(nameInput)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.ad_block_subscription_custom)
            .setView(container)
            .setNegativeButton(android.R.string.cancel, null)
            // 确认后交给 ViewModel 在后台添加并立即下载。
            .setPositiveButton(R.string.ad_block_subscription_add) { _, _ ->
                viewModel.add(urlInput.text.toString(), nameInput.text.toString())
            }
            .show()
    }

    private fun showSubscriptionActions(subscription: AdBlockSubscription) {
        // 操作顺序：更新、复制、删除；删除需二次确认。
        val actions = listOf<Pair<Int, () -> Unit>>(
            R.string.ad_block_subscription_update to { viewModel.updateNow(subscription.id) },
            R.string.ad_block_subscription_copy_url to { copyUrl(subscription.url) },
            R.string.ad_block_subscription_delete to { confirmDelete(subscription) },
        )
        AlertDialog.Builder(this)
            .setTitle(subscription.name)
            .setItems(actions.map { getString(it.first) }.toTypedArray()) { _, index -> actions[index].second() }
            .show()
    }

    private fun confirmDelete(subscription: AdBlockSubscription) {
        AlertDialog.Builder(this)
            .setTitle(R.string.ad_block_subscription_delete)
            .setMessage(getString(R.string.ad_block_subscription_delete_message, subscription.name))
            .setNegativeButton(android.R.string.cancel, null)
            // 删除会同时移除已下载的规则文件，返回浏览器后快照随之重编译。
            .setPositiveButton(R.string.ad_block_subscription_delete) { _, _ -> viewModel.delete(subscription.id) }
            .show()
    }

    private fun copyUrl(url: String) {
        // 订阅地址不含凭据，可直接写入剪贴板。
        getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText(getString(R.string.ad_block_subscription_copy_url), url))
        Toast.makeText(this, R.string.ad_block_subscription_url_copied, Toast.LENGTH_SHORT).show()
    }

    /** 状态行优先显示进行中，其次显示失败原因，最后是规则数与更新时间。 */
    private fun statusText(subscription: AdBlockSubscription): String {
        if (subscription.id in latestState.updatingIds) return getString(R.string.ad_block_subscription_updating)
        // 时间按系统日期与时间格式显示，跟随用户区域设置。
        val summary = subscription.lastSuccessfulUpdateEpochMs?.let { time ->
            getString(
                R.string.ad_block_subscription_status_rules,
                subscription.networkRuleCount,
                subscription.cosmeticRuleCount,
                DateFormat.getDateFormat(this).format(time) + " " + DateFormat.getTimeFormat(this).format(time),
            )
        } ?: getString(R.string.ad_block_subscription_status_never)
        // 失败原因与上次成功的摘要同时显示，说明旧规则仍在生效。
        val error = subscription.lastError?.let { reason ->
            getString(
                when (reason) {
                    AdBlockSubscriptionError.NETWORK -> R.string.ad_block_subscription_error_network
                    AdBlockSubscriptionError.HTTP -> R.string.ad_block_subscription_error_http
                    AdBlockSubscriptionError.TOO_LARGE -> R.string.ad_block_subscription_error_too_large
                    AdBlockSubscriptionError.NOT_A_FILTER_LIST -> R.string.ad_block_subscription_error_format
                    AdBlockSubscriptionError.STORAGE -> R.string.ad_block_subscription_error_storage
                },
            )
        }
        return listOfNotNull(error, summary).joinToString("\n")
    }

    private inner class SubscriptionAdapter : BaseAdapter() {
        override fun getCount(): Int = latestState.subscriptions.size

        override fun getItem(position: Int): AdBlockSubscription = latestState.subscriptions[position]

        // 稳定 ID 来自订阅 ID，列表刷新时不会错位复用。
        override fun getItemId(position: Int): Long = getItem(position).id.hashCode().toLong()

        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            // 复用行时先解绑开关监听，防止回显状态被当作用户切换。
            val row = recycled ?: layoutInflater.inflate(R.layout.item_ad_block_subscription, parent, false)
            val subscription = getItem(position)
            row.findViewById<TextView>(R.id.ad_block_subscription_name).text = subscription.name
            row.findViewById<TextView>(R.id.ad_block_subscription_url).text = subscription.url
            // 状态行最多两行：失败原因 + 规则摘要。
            row.findViewById<TextView>(R.id.ad_block_subscription_status).text = statusText(subscription)
            row.findViewById<Switch>(R.id.ad_block_subscription_switch).apply {
                setOnCheckedChangeListener(null)
                isChecked = subscription.enabled
                setOnCheckedChangeListener { _, enabled -> viewModel.setEnabled(subscription.id, enabled) }
            }
            return row
        }
    }

    private companion object {
        const val DIALOG_PADDING_DP = 20
    }
}
