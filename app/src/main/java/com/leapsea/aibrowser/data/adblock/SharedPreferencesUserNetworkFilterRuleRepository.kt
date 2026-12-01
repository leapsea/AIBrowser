package com.leapsea.aibrowser.data.adblock

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRule
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRuleAction
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRuleAddResult
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRulePolicy
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRuleRepository
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRuleScope

/**
 * 用户规则与内置插件分开存储，应用升级不会覆盖用户决定。
 * 旧版域名集合直接作为 HOST/BLOCK 读取，无需破坏性迁移。
 * 三类规则使用独立集合，避免对旧数据引入额外序列化格式。
 * 禁用状态也按类型分开，同文本的拦截与放行不会互相覆盖。
 * SharedPreferences 只保存用户规则，命中历史仍由当前 Tab 的网络日志管理。
 * 所有写入都在仓储内重新归一化，界面传入的非法值不会落盘。
 */
class SharedPreferencesUserNetworkFilterRuleRepository(context: Context) : UserNetworkFilterRuleRepository {
    private val preferences: SharedPreferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    override fun rules(): List<UserNetworkFilterRule> = buildList {
        // 读取顺序不代表优先级，最终匹配顺序由编译器统一生成。
        addRules(KEY_BLOCKED_HOST_SUFFIXES, KEY_DISABLED_HOST_SUFFIXES, UserNetworkFilterRuleScope.HOST, UserNetworkFilterRuleAction.BLOCK)
        addRules(KEY_BLOCKED_URLS, KEY_DISABLED_BLOCKED_URLS, UserNetworkFilterRuleScope.URL, UserNetworkFilterRuleAction.BLOCK)
        addRules(KEY_ALLOWED_URLS, KEY_DISABLED_ALLOWED_URLS, UserNetworkFilterRuleScope.URL, UserNetworkFilterRuleAction.ALLOW)
    }.sortedWith(compareBy(UserNetworkFilterRule::scope, UserNetworkFilterRule::action, UserNetworkFilterRule::value))

    override fun add(rule: UserNetworkFilterRule): UserNetworkFilterRuleAddResult {
        // 容量按三类规则总和限制，防止用多个集合绕过上限。
        val normalized = UserNetworkFilterRulePolicy.normalize(rule)
            ?: return UserNetworkFilterRuleAddResult.INVALID_RULE
        synchronized(preferences) {
            val currentRules = rules()
            if (currentRules.any { it.key == normalized.key }) return UserNetworkFilterRuleAddResult.ALREADY_EXISTS
            if (currentRules.size >= UserNetworkFilterRulePolicy.MAX_RULES) {
                return UserNetworkFilterRuleAddResult.LIMIT_REACHED
            }
            val keys = keysFor(normalized)
            preferences.edit()
                .putStringSet(keys.values, normalizedSet(keys.values, normalized.scope) + normalized.value)
                .putStringSet(keys.disabled, normalizedSet(keys.disabled, normalized.scope) - normalized.value)
                .apply()
        }
        return UserNetworkFilterRuleAddResult.ADDED
    }

    override fun remove(rule: UserNetworkFilterRule): Boolean {
        val normalized = UserNetworkFilterRulePolicy.normalize(rule) ?: return false
        val keys = keysFor(normalized)
        synchronized(preferences) {
            val current = normalizedSet(keys.values, normalized.scope)
            if (normalized.value !in current) return false
            preferences.edit()
                .putStringSet(keys.values, current - normalized.value)
                .putStringSet(keys.disabled, normalizedSet(keys.disabled, normalized.scope) - normalized.value)
                .apply()
        }
        return true
    }

    override fun setEnabled(rule: UserNetworkFilterRule, enabled: Boolean): Boolean {
        val normalized = UserNetworkFilterRulePolicy.normalize(rule) ?: return false
        val keys = keysFor(normalized)
        synchronized(preferences) {
            if (normalized.value !in normalizedSet(keys.values, normalized.scope)) return false
            val disabled = normalizedSet(keys.disabled, normalized.scope)
            preferences.edit()
                .putStringSet(keys.disabled, if (enabled) disabled - normalized.value else disabled + normalized.value)
                .apply()
        }
        return true
    }

    @SuppressLint("UseKtx") // 整体恢复需要同步感知提交失败，才能交给上层执行回滚。
    override fun replaceAll(rules: List<UserNetworkFilterRule>) {
        // 整体替换不调用 add/remove 循环，避免中途结果被请求线程读取。
        require(rules.size <= UserNetworkFilterRulePolicy.MAX_RULES) { "NETWORK_FILTER_RULE_LIMIT" }
        val normalized = rules.map { rule ->
            requireNotNull(UserNetworkFilterRulePolicy.normalize(rule)) { "NETWORK_FILTER_RULE_INVALID" }
        }
        require(normalized.map(UserNetworkFilterRule::key).distinct().size == normalized.size) {
            "NETWORK_FILTER_RULE_DUPLICATE"
        }
        // 先在内存按类别投影，再用单次 commit 同步替换全部相关键。
        fun values(scope: UserNetworkFilterRuleScope, action: UserNetworkFilterRuleAction): Set<String> =
            normalized.filter { it.scope == scope && it.action == action }.mapTo(linkedSetOf(), UserNetworkFilterRule::value)
        fun disabled(scope: UserNetworkFilterRuleScope, action: UserNetworkFilterRuleAction): Set<String> =
            // 禁用集合只能是对应 values 集合的子集，其身不创建规则。
            normalized.filter { it.scope == scope && it.action == action && !it.enabled }
                .mapTo(linkedSetOf(), UserNetworkFilterRule::value)
        check(
            preferences.edit()
                .putStringSet(KEY_BLOCKED_HOST_SUFFIXES, values(UserNetworkFilterRuleScope.HOST, UserNetworkFilterRuleAction.BLOCK))
                .putStringSet(KEY_DISABLED_HOST_SUFFIXES, disabled(UserNetworkFilterRuleScope.HOST, UserNetworkFilterRuleAction.BLOCK))
                .putStringSet(KEY_BLOCKED_URLS, values(UserNetworkFilterRuleScope.URL, UserNetworkFilterRuleAction.BLOCK))
                .putStringSet(KEY_DISABLED_BLOCKED_URLS, disabled(UserNetworkFilterRuleScope.URL, UserNetworkFilterRuleAction.BLOCK))
                .putStringSet(KEY_ALLOWED_URLS, values(UserNetworkFilterRuleScope.URL, UserNetworkFilterRuleAction.ALLOW))
                .putStringSet(KEY_DISABLED_ALLOWED_URLS, disabled(UserNetworkFilterRuleScope.URL, UserNetworkFilterRuleAction.ALLOW))
                .commit(),
        ) { "无法恢复用户网络过滤规则" }
    }

    private fun MutableList<UserNetworkFilterRule>.addRules(
        valuesKey: String,
        disabledKey: String,
        scope: UserNetworkFilterRuleScope,
        action: UserNetworkFilterRuleAction,
    ) {
        val disabled = normalizedSet(disabledKey, scope)
        normalizedSet(valuesKey, scope).forEach { value ->
            add(UserNetworkFilterRule(value, scope, action, value !in disabled))
        }
    }

    /** 读取时忽略损坏条目，过滤引擎必须在持久化数据异常时失败开放。 */
    private fun normalizedSet(key: String, scope: UserNetworkFilterRuleScope): Set<String> =
        preferences.getStringSet(key, emptySet()).orEmpty().mapNotNull { value ->
            when (scope) {
                UserNetworkFilterRuleScope.HOST -> UserNetworkFilterRulePolicy.normalizeHost(value)
                UserNetworkFilterRuleScope.URL -> UserNetworkFilterRulePolicy.normalizeUrl(value)
            }
        }.toSet()

    private fun keysFor(rule: UserNetworkFilterRule): RuleKeys = when {
        rule.scope == UserNetworkFilterRuleScope.HOST -> RuleKeys(KEY_BLOCKED_HOST_SUFFIXES, KEY_DISABLED_HOST_SUFFIXES)
        rule.action == UserNetworkFilterRuleAction.BLOCK -> RuleKeys(KEY_BLOCKED_URLS, KEY_DISABLED_BLOCKED_URLS)
        else -> RuleKeys(KEY_ALLOWED_URLS, KEY_DISABLED_ALLOWED_URLS)
    }

    private data class RuleKeys(val values: String, val disabled: String)

    private companion object {
        const val PREFERENCES_NAME = "user_network_filter_rules"
        const val KEY_BLOCKED_HOST_SUFFIXES = "blocked_host_suffixes"
        const val KEY_DISABLED_HOST_SUFFIXES = "disabled_host_suffixes"
        const val KEY_BLOCKED_URLS = "blocked_urls"
        const val KEY_DISABLED_BLOCKED_URLS = "disabled_blocked_urls"
        const val KEY_ALLOWED_URLS = "allowed_urls"
        const val KEY_DISABLED_ALLOWED_URLS = "disabled_allowed_urls"
    }
}
