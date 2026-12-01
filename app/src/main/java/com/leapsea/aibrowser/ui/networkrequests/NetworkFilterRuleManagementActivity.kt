package com.leapsea.aibrowser.ui.networkrequests

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ListView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.viewModels
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.appGraph
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRule
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRuleAction
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRuleScope
import com.leapsea.aibrowser.ui.base.BaseChildActivity
import com.leapsea.aibrowser.ui.base.ScreenViewModelFactory

/**
 * 用户资源规则管理页；内置规则仍归属插件，不在此展开或改写。
 * 页面管理 URL 拦截、域名拦截和 URL 放行，广告插件总开关仍由原设置入口管理。
 * 搜索、启停和删除经 ViewModel/Repository 收口，不直接读写偏好数据。
 * 列表使用回收行并完整重绑 Switch，避免旧监听器在滚动复用时改写其他规则。
 */
class NetworkFilterRuleManagementActivity : BaseChildActivity() {
    private val viewModel: NetworkFilterRuleManagementViewModel by viewModels {
        ScreenViewModelFactory {
            NetworkFilterRuleManagementViewModel(appGraph.userNetworkFilterRuleRepository)
        }
    }
    private lateinit var search: EditText
    private lateinit var list: ListView
    private lateinit var empty: TextView
    private val adapter = RuleAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setChildContentView(R.layout.activity_network_filter_rules, R.string.network_filter_rules_title)
        search = findViewById(R.id.network_filter_rule_search)
        list = findViewById(R.id.network_filter_rule_list)
        empty = findViewById(R.id.network_filter_rule_empty)
        list.adapter = adapter
        list.emptyView = empty
        // 输入只过滤内存快照，不在每个字符变化时执行网络或刷新浏览器。
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(text: Editable?) = viewModel.refresh(text?.toString().orEmpty())
        })
        // 行点击保留给键盘/无障碍聚焦，复制与删除放在明确的长按菜单中。
        list.setOnItemLongClickListener { _, _, position, _ ->
            adapter.getItem(position).let(::showRuleActions)
            true
        }
        viewModel.state.observe(this) { state ->
            adapter.submit(state.visibleRules)
            setChildSubtitle(getString(R.string.network_filter_rules_count, state.allRules.size))
            empty.setText(
                if (state.allRules.isEmpty()) R.string.network_filter_rules_empty
                else R.string.network_filter_rules_search_empty,
            )
        }
        viewModel.refresh()
    }

    /** 菜单标题展示完整规则值，列表省略不会影响复制或删除目标。 */
    private fun showRuleActions(rule: UserNetworkFilterRule) {
        AlertDialog.Builder(this)
            .setTitle(rule.value)
            .setItems(
                arrayOf(
                    getString(R.string.network_filter_rule_copy),
                    getString(R.string.network_filter_rule_delete),
                ),
            ) { _, index ->
                when (index) {
                    0 -> copyRule(rule)
                    1 -> confirmDelete(rule)
                }
            }
            .show()
    }

    /** 剪贴板只包含当前规则值，不拼接动作或其他请求信息。 */
    private fun copyRule(rule: UserNetworkFilterRule) {
        getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText(getString(R.string.network_filter_rule_value), rule.value))
        Toast.makeText(this, R.string.network_filter_rule_copied, Toast.LENGTH_SHORT).show()
    }

    /** 删除会影响后续资源请求，确认框展示完整目标以避免误删。 */
    private fun confirmDelete(rule: UserNetworkFilterRule) {
        AlertDialog.Builder(this)
            .setTitle(R.string.network_filter_rule_delete_title)
            .setMessage(getString(R.string.network_filter_rule_delete_message, rule.value))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.network_filter_rule_delete) { _, _ -> viewModel.remove(rule) }
            .show()
    }

    private inner class RuleAdapter : BaseAdapter() {
        // Adapter 只保存 ViewModel 发布的不可变可见列表，不自行执行搜索。
        private var rules: List<UserNetworkFilterRule> = emptyList()

        fun submit(value: List<UserNetworkFilterRule>) {
            rules = value
            notifyDataSetChanged()
        }

        override fun getCount(): Int = rules.size
        override fun getItem(position: Int): UserNetworkFilterRule = rules[position]
        override fun getItemId(position: Int): Long = getItem(position).key.hashCode().toLong()

        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            // 先解除旧监听器再设置 checked，避免回收行绑定过程触发一次仓储写入。
            val row = recycled ?: layoutInflater.inflate(R.layout.item_network_filter_rule, parent, false)
            val rule = getItem(position)
            row.findViewById<TextView>(R.id.network_filter_rule_host).text = rule.value
            row.findViewById<TextView>(R.id.network_filter_rule_status).setText(
                rule.statusText,
            )
            row.findViewById<Switch>(R.id.network_filter_rule_switch).apply {
                setOnCheckedChangeListener(null)
                isChecked = rule.enabled
                setOnCheckedChangeListener { _, checked -> viewModel.setEnabled(rule, checked) }
            }
            return row
        }
    }

    private val UserNetworkFilterRule.statusText: Int
        get() = when {
            !enabled && action == UserNetworkFilterRuleAction.ALLOW -> R.string.network_filter_rule_allow_url_disabled
            !enabled && scope == UserNetworkFilterRuleScope.URL -> R.string.network_filter_rule_block_url_disabled
            !enabled -> R.string.network_filter_rule_block_host_disabled
            action == UserNetworkFilterRuleAction.ALLOW -> R.string.network_filter_rule_allow_url
            scope == UserNetworkFilterRuleScope.URL -> R.string.network_filter_rule_block_url
            else -> R.string.network_filter_rule_block_host
        }
}
