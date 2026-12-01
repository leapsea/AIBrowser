package com.leapsea.aibrowser.domain.adblock

import java.net.URI
import java.util.Locale

/** 用户自定义网络规则在编译结果中的来源标识；组合过滤器据此让用户规则优先于订阅。 */
const val USER_NETWORK_FILTER_SOURCE = "org.leapsea.user-adblock"

enum class UserNetworkFilterRuleAddResult {
    // 写入结果区分幂等命中和容量限制，UI 不伪造成功状态。
    ADDED,
    ALREADY_EXISTS,
    LIMIT_REACHED,
    INVALID_RULE,
}

enum class UserNetworkFilterRuleScope {
    URL,
    HOST,
}

enum class UserNetworkFilterRuleAction {
    BLOCK,
    ALLOW,
}

data class UserNetworkFilterRule(
    val value: String,
    val scope: UserNetworkFilterRuleScope,
    val action: UserNetworkFilterRuleAction,
    val enabled: Boolean,
) {
    /** 稳定键同时包含类型和动作，相同文本的域名规则与 URL 规则不会冲突。 */
    val key: String
        get() = "${action.name}:${scope.name}:$value"
}

interface UserNetworkFilterRuleRepository {
    /** 返回值是不可变快照，请求线程不直接访问持久化容器。 */
    fun rules(): List<UserNetworkFilterRule>
    fun activeRules(): List<UserNetworkFilterRule> = rules().filter(UserNetworkFilterRule::enabled)
    fun add(rule: UserNetworkFilterRule): UserNetworkFilterRuleAddResult
    fun remove(rule: UserNetworkFilterRule): Boolean
    fun setEnabled(rule: UserNetworkFilterRule, enabled: Boolean): Boolean
    /** 导入前已完成全量校验，实现应将所有集合一次性落盘。 */
    fun replaceAll(rules: List<UserNetworkFilterRule>)
}

/**
 * 用户规则只作用于 HTTPS 子资源。顶层 HTML 导航不提供拦截入口，
 * 避免用户误操作后整个页面变成空白；iframe 和页内 HTML 仍属于子资源。
 */
object UserNetworkFilterRulePolicy {
    const val MAX_RULES = 500

    fun hostForSubresource(url: String, mainFrame: Boolean): String? {
        if (mainFrame) return null
        return hostForUrl(url)
    }

    fun urlForSubresource(url: String, mainFrame: Boolean): String? {
        if (mainFrame) return null
        return normalizeUrl(url)
    }

    fun normalize(rule: UserNetworkFilterRule): UserNetworkFilterRule? {
        val normalizedValue = when (rule.scope) {
            UserNetworkFilterRuleScope.HOST -> normalizeHost(rule.value)
            UserNetworkFilterRuleScope.URL -> normalizeUrl(rule.value)
        } ?: return null
        // 域名级放行会使整站插件规则失效，取消拦截只允许精确 URL 例外。
        if (rule.action == UserNetworkFilterRuleAction.ALLOW && rule.scope != UserNetworkFilterRuleScope.URL) {
            return null
        }
        return rule.copy(value = normalizedValue)
    }

    fun normalizeUrl(url: String): String? {
        val candidate = url.trim().substringBefore('#')
        if (candidate.length !in 1..MAX_URL_LENGTH) return null
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.userInfo != null || uri.host.isNullOrBlank()) {
            return null
        }
        return candidate
    }

    fun hostForUrl(url: String): String? {
        val normalizedUrl = normalizeUrl(url) ?: return null
        val host = runCatching { URI(normalizedUrl).host }.getOrNull().orEmpty()
        return normalizeHost(host)
    }

    fun normalizeHost(host: String): String? {
        val normalized = host.trim().trimEnd('.').lowercase(Locale.ROOT)
        if (normalized.length !in 1..MAX_HOST_LENGTH) return null
        // URI 来源仍做独立校验，防止持久化层被其他调用方绕过。
        if (!HOST_PATTERN.matches(normalized)) return null
        return normalized
    }

    private const val MAX_HOST_LENGTH = 253
    private const val MAX_URL_LENGTH = 8_192
    private val HOST_PATTERN = Regex(
        "(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)*" +
            "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?",
    )
}
