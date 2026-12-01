package com.leapsea.aibrowser.domain.adblock

import java.net.URI
import java.util.Locale

/**
 * 浏览器一次可用的完整广告过滤快照：内置插件与用户规则引擎、订阅网络引擎和两套元素隐藏索引。
 *
 * 判定优先级：用户规则（放行或拦截）> 订阅规则（含 `@@` 例外）> 内置插件规则。
 * 用户在网络日志里“取消拦截此 URL”写入的放行规则因此能覆盖订阅的误拦。
 * 快照不可变，可被 WebView 请求线程并发读取；[revision] 标识编译输入，用于跳过无变化的重建。
 */
class AdBlockFilterSet(
    val revision: String,
    private val primary: NetworkFilterEngine,
    private val subscriptions: AbpNetworkFilterEngine,
    private val subscriptionIds: List<String>,
    val pluginCosmetic: CosmeticFilterEngine,
    private val subscriptionCosmetic: AbpCosmeticFilterIndex,
) {
    fun evaluate(request: NetworkFilterRequest): NetworkFilterDecision {
        // 内置/用户引擎只处理 HTTPS 子资源；主框架始终放行。
        val primaryRule = primary.match(request)
        if (primaryRule != null && primaryRule.pluginId == USER_NETWORK_FILTER_SOURCE) return decisionOf(primaryRule)
        // 订阅只作用于子资源，与“主页面始终放行”的产品约束一致。
        if (!request.mainFrame && !subscriptions.isEmpty()) {
            subscriptionRequest(request)?.let { abpRequest ->
                when (val decision = subscriptions.evaluate(abpRequest)) {
                    is AbpDecision.Block -> return NetworkFilterDecision.Block(
                        pluginId = SUBSCRIPTION_SOURCE_PREFIX + subscriptionIds.getOrElse(decision.rule.sourceIndex) { "unknown" },
                        ruleId = decision.rule.text.take(MAX_RULE_ID_LENGTH),
                    )
                    is AbpDecision.Allow -> return NetworkFilterDecision.Allow
                    AbpDecision.None -> Unit
                }
            }
        }
        // 订阅未表态时回落到内置插件规则。
        return primaryRule?.let(::decisionOf) ?: NetworkFilterDecision.Allow
    }

    /** 订阅元素隐藏选择器；页面被 `$elemhide`/`$generichide` 例外时相应收窄。 */
    fun subscriptionSelectors(pageUrl: String?): List<String> {
        if (subscriptionCosmetic.isEmpty()) return emptyList()
        // 内置首页、data: 等非 HTTP 页面不注入订阅样式。
        val host = pageUrl.httpHost() ?: return emptyList()
        return subscriptionCosmetic.selectorsFor(host, subscriptions.pageFlags(pageUrl, host))
    }

    fun isEmpty(): Boolean = primary.isEmpty() && subscriptions.isEmpty() && pluginCosmetic.isEmpty() &&
        subscriptionCosmetic.isEmpty()

    // fragment 不属于 HTTP 请求，匹配前去掉以免误命中。
    private fun subscriptionRequest(request: NetworkFilterRequest): AbpRequest? {
        val host = request.requestUrl.httpHost() ?: return null
        return AbpRequest(
            url = request.requestUrl.substringBefore('#'),
            host = host,
            topFrameHost = request.topFrameUrl.httpHost(),
            type = AbpRequest.typeOf(request.resourceType, request.mainFrame),
            topFrameUrl = request.topFrameUrl,
        )
    }

    private fun decisionOf(rule: CompiledNetworkFilterRule): NetworkFilterDecision = when (rule.action) {
        NetworkFilterAction.ALLOW -> NetworkFilterDecision.Allow
        NetworkFilterAction.BLOCK -> NetworkFilterDecision.Block(rule.pluginId, rule.ruleId)
    }

    private fun String?.httpHost(): String? {
        val uri = this?.let { runCatching { URI(it) }.getOrNull() } ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return null
        return uri.host?.lowercase(Locale.ROOT)?.takeIf(String::isNotEmpty)
    }

    companion object {
        const val SUBSCRIPTION_SOURCE_PREFIX = "org.leapsea.subscription."
        private const val MAX_RULE_ID_LENGTH = 200

        fun disabled(): AdBlockFilterSet = AdBlockFilterSet(
            revision = "disabled",
            primary = NetworkFilterEngine.disabled(),
            subscriptions = AbpNetworkFilterEngine.disabled(),
            subscriptionIds = emptyList(),
            pluginCosmetic = CosmeticFilterEngine.disabled(),
            subscriptionCosmetic = AbpCosmeticFilterIndex.disabled(),
        )
    }
}
