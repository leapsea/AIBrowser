package com.leapsea.aibrowser.ui.networkrequests

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.widget.Toast
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.appGraph
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRule
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRuleAction
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRuleAddResult
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRulePolicy
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRuleScope
import com.leapsea.aibrowser.domain.networkrequests.NetworkRequestRecord
import com.leapsea.aibrowser.domain.plugin.PluginCapability
import com.leapsea.aibrowser.ui.downloads.PendingDownloadUrlCoordinator

/**
 * 网络日志列表（长按）与详情页共用的请求操作：复制、下载、URL/域名拦截与取消拦截。
 *
 * 规则写入复用用户网络过滤规则仓储与广告过滤插件开关，不建立第二套拦截状态；
 * 下载通过一次性令牌把 URL 与当时请求头交给下载管理页，由下载器重新发起请求。
 * 对象只在 Activity 生命周期内使用，不跨页面保存。
 */
class NetworkRequestActions(
    private val activity: Activity,
    private val tabId: String,
    private val onRulesChanged: () -> Unit,
) {
    // AppGraph 是进程级单例，持有它不会延长 Activity 生命周期。
    private val graph = activity.appGraph
    private var allowedUrls: Set<String> = emptySet()

    init {
        refreshRuleSnapshot()
    }

    /**
     * 资源操作菜单：拦截与下载放在最前，满足列表“长按即可拦截/下载”的操作路径。
     * 详情页底部栏已有独立的下载按钮，调用时传 [includeDownload] = false 避免重复入口。
     */
    fun showQuickActions(record: NetworkRequestRecord, includeDownload: Boolean = true) {
        val actions = mutableListOf<Pair<Int, () -> Unit>>()
        UserNetworkFilterRulePolicy.urlForSubresource(record.url, record.mainFrame)?.let { url ->
            if (record.blockedBy == null) {
                actions += R.string.network_request_block_url to { blockRule(blockUrlRule(url)) }
                UserNetworkFilterRulePolicy.hostForUrl(url)?.let { host ->
                    actions += R.string.network_request_block_host to { confirmBlockHost(host) }
                }
            } else if (!isUrlAllowed(url)) {
                actions += R.string.network_request_unblock_url to { allowUrl(url) }
            }
        }
        // 被拦截的请求不提供下载，避免绕过用户刚设置的拦截。
        if (includeDownload && canDownload(record)) {
            actions += R.string.network_request_download to { downloadResource(record) }
        }
        actions += R.string.network_request_copy_url to { copyUrl(record.url) }
        actions += R.string.network_request_manage_block_rules to { openRuleManagement() }
        AlertDialog.Builder(activity)
            .setTitle(R.string.network_request_actions)
            .setItems(actions.map { activity.getString(it.first) }.toTypedArray()) { _, index ->
                actions.getOrNull(index)?.second?.invoke()
            }
            .show()
    }

    /** 历史拦截记录不改写；此查询只用当前启用规则标记用户已取消拦截。 */
    fun isUrlAllowed(url: String): Boolean = UserNetworkFilterRulePolicy.normalizeUrl(url) in allowedUrls

    /** 规则快照在 Activity 事件边界刷新，ListView 绑定每行时不重复读取 SharedPreferences。 */
    // 在 Activity onResume 与规则写入后调用，保持标记与持久化规则同步。
    fun refreshRuleSnapshot() {
        allowedUrls = graph.userNetworkFilterRuleRepository.activeRules().asSequence()
            .filter { it.scope == UserNetworkFilterRuleScope.URL && it.action == UserNetworkFilterRuleAction.ALLOW }
            .mapTo(linkedSetOf(), UserNetworkFilterRule::value)
    }

    /** 被拦截的请求不提供下载，避免绕过用户设置的拦截。 */
    fun canDownload(record: NetworkRequestRecord): Boolean = record.blockedBy == null

    /** 下载页通过一次性令牌取得 URL 和当时头，Cookie 在此刻才按 Tab Profile 读取。 */
    fun downloadResource(record: NetworkRequestRecord) {
        PendingDownloadUrlCoordinator.launch(
            context = activity,
            url = record.url,
            requestHeaders = graph.networkRequestRepository.requestHeadersForDownload(tabId, record.id),
        )
    }

    fun copyUrl(url: String) = copyText(activity.getString(R.string.network_request_url_label), url, R.string.network_request_url_copied)

    /** 详情文本复制：调用方保证 Header 已脱敏。 */
    fun copyText(label: String, text: String, toastRes: Int) {
        // 复制内容由调用方保证已脱敏。
        val clipboard = activity.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(activity, toastRes, Toast.LENGTH_SHORT).show()
    }

    fun openRuleManagement() {
        activity.startActivity(Intent(activity, NetworkFilterRuleManagementActivity::class.java))
    }

    /** 域名拦截会影响后续同域子资源，确认框必须在写入前暴露范围。 */
    private fun confirmBlockHost(host: String) {
        AlertDialog.Builder(activity)
            .setTitle(R.string.network_request_block_host_title)
            .setMessage(activity.getString(R.string.network_request_block_host_message, host))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.network_request_block_host_confirm) { _, _ ->
                blockRule(
                    UserNetworkFilterRule(
                        value = host,
                        scope = UserNetworkFilterRuleScope.HOST,
                        action = UserNetworkFilterRuleAction.BLOCK,
                        enabled = true,
                    ),
                )
            }
            .show()
    }

    private fun blockUrlRule(url: String) = UserNetworkFilterRule(
        value = url,
        scope = UserNetworkFilterRuleScope.URL,
        action = UserNetworkFilterRuleAction.BLOCK,
        enabled = true,
    )

    /**
     * 取消拦截使用精确 URL 放行规则，因此无论原记录命中用户域名、订阅还是内置插件，
     * 都不会意外放开同域的其他资源。历史日志仍保留“已拦截”状态。
     */
    private fun allowUrl(url: String) {
        val exactBlock = blockUrlRule(url)
        graph.userNetworkFilterRuleRepository.remove(exactBlock)
        blockRule(exactBlock.copy(action = UserNetworkFilterRuleAction.ALLOW))
    }

    /** 成功写入后同步打开现有插件开关，不建立第二套广告过滤状态。 */
    private fun blockRule(rule: UserNetworkFilterRule) {
        // 没有网络过滤插件时无法生效，直接提示而不是写入无效规则。
        val networkPluginIds = graph.pluginRegistry.withCapability(PluginCapability.NETWORK_FILTER)
            .mapTo(linkedSetOf()) { it.manifest.id }
        if (networkPluginIds.isEmpty()) {
            Toast.makeText(activity, R.string.ad_block_settings_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        val result = graph.userNetworkFilterRuleRepository.add(rule)
        if (result == UserNetworkFilterRuleAddResult.ADDED ||
            result == UserNetworkFilterRuleAddResult.ALREADY_EXISTS
        ) {
            // 与设置页共用插件开关，用户关闭广告过滤后自定义规则也会暂停。
            networkPluginIds.forEach { graph.pluginEnablementRepository.setEnabled(it, true) }
        }
        // 用户已经在网络日志中发起动作，成功时不再弹 Toast 或额外提示条。
        if (result == UserNetworkFilterRuleAddResult.LIMIT_REACHED ||
            result == UserNetworkFilterRuleAddResult.INVALID_RULE
        ) {
            Toast.makeText(activity, R.string.network_request_rule_write_failed, Toast.LENGTH_SHORT).show()
        }
        refreshRuleSnapshot()
        onRulesChanged()
    }
}
