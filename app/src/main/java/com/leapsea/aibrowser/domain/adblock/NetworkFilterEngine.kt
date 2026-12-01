package com.leapsea.aibrowser.domain.adblock

import com.leapsea.aibrowser.domain.networkrequests.NetworkResourceType
import java.net.URI
import java.util.Locale

enum class NetworkFilterAction {
    ALLOW,
    BLOCK,
}

data class NetworkFilterRequest(
    val requestUrl: String,
    val topFrameUrl: String?,
    val method: String,
    val mainFrame: Boolean,
    // 订阅规则的类型选项（script、image 等）依赖资源分类；内置插件与用户规则不使用该字段。
    val resourceType: NetworkResourceType? = null,
)

data class CompiledNetworkFilterRule(
    val pluginId: String,
    val ruleId: String,
    val action: NetworkFilterAction,
    val requestHostSuffix: String,
    val allowedTopFrameHosts: Set<String>,
    val priority: Int,
    val sourceOrder: Int,
    // 为 null 时按域名后缀匹配；非 null 时还必须命中完整 URL。
    val requestUrlExact: String? = null,
)

sealed interface NetworkFilterDecision {
    data object Allow : NetworkFilterDecision
    data class Block(val pluginId: String, val ruleId: String) : NetworkFilterDecision
}

/**
 * 不可变、无锁的请求匹配器；JSON 解析与持久化均位于请求路径之外。
 * 规则先按请求域名后缀分组，每个 WebView 资源回调只扫描可能命中的小集合。
 * URL 规则在域名命中后再检查完整值，查询参数属于精确匹配的一部分。
 * 用户放行与拦截共用相同优先级时，放行先于拦截，保证取消操作可生效。
 * 主框架和非 HTTPS 请求在匹配前失败开放，防止规则造成整页不可用。
 */
class NetworkFilterEngine(rules: List<CompiledNetworkFilterRule>) {
    private val ruleOrder =
        compareByDescending<CompiledNetworkFilterRule> { it.priority }
            .thenBy { if (it.action == NetworkFilterAction.ALLOW) 0 else 1 }
            .thenBy { it.pluginId }
            .thenBy { it.sourceOrder }
    private val rulesByRequestHostSuffix = rules.groupBy { it.requestHostSuffix }
        .mapValues { (_, matchingRules) -> matchingRules.sortedWith(ruleOrder) }

    fun evaluate(request: NetworkFilterRequest): NetworkFilterDecision {
        val matchedRule = match(request) ?: return NetworkFilterDecision.Allow
        return when (matchedRule.action) {
            NetworkFilterAction.ALLOW -> NetworkFilterDecision.Allow
            NetworkFilterAction.BLOCK -> NetworkFilterDecision.Block(matchedRule.pluginId, matchedRule.ruleId)
        }
    }

    /** 返回最终生效的规则（放行或拦截）；组合过滤器据此判断是否由用户规则做出决定。 */
    fun match(request: NetworkFilterRequest): CompiledNetworkFilterRule? {
        // 顶层导航不进入后缀匹配，即使资源域名与主页域名相同也不会误伤页面。
        if (request.mainFrame) return null
        val requestUri = request.requestUrl.toSafeHttpsUri() ?: return null
        val topFrameUri = request.topFrameUrl?.toSafeHttpsUri() ?: return null
        val normalizedRequestUrl = request.requestUrl.substringBefore('#')
        val requestHost = requestUri.host.lowercase(Locale.ROOT)
        val topFrameHost = topFrameUri.host.lowercase(Locale.ROOT)
        var rule: CompiledNetworkFilterRule? = null
        // 从完整 host 向父域逐级查找，既支持精确域名也支持子域名规则。
        requestHost.hostSuffixes().forEach { suffix ->
            rulesByRequestHostSuffix[suffix].orEmpty().forEach { candidate ->
                val current = rule
                if (
                    candidate.allowedTopFrameHosts.any { permission -> permission.matchesHost(topFrameHost) } &&
                    (candidate.requestUrlExact == null || candidate.requestUrlExact == normalizedRequestUrl) &&
                    (current == null || ruleOrder.compare(candidate, current) < 0)
                ) {
                    rule = candidate
                }
            }
        }
        return rule
    }

    fun isEmpty(): Boolean = rulesByRequestHostSuffix.isEmpty()

    private fun String.toSafeHttpsUri(): URI? = runCatching { URI(this) }.getOrNull()?.takeIf { uri ->
        uri.scheme.equals("https", ignoreCase = true) &&
            !uri.host.isNullOrBlank() &&
            uri.userInfo == null
    }

    private fun String.hostSuffixes(): Sequence<String> = sequence {
        var offset = 0
        while (offset < length) {
            yield(substring(offset))
            val dot = indexOf('.', offset)
            if (dot == -1) break
            offset = dot + 1
        }
    }

    private fun String.matchesSuffix(suffix: String): Boolean = this == suffix || endsWith(".$suffix")

    private fun String.matchesHost(host: String): Boolean = when {
        this == "*" -> true
        startsWith("*.") -> host.matchesSuffix(removePrefix("*."))
        else -> host == this
    }

    companion object {
        fun disabled(): NetworkFilterEngine = NetworkFilterEngine(emptyList())
    }
}
