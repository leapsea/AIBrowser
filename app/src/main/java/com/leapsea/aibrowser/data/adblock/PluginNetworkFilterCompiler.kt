package com.leapsea.aibrowser.data.adblock

import com.leapsea.aibrowser.core.AppError
import com.leapsea.aibrowser.domain.adblock.CompiledNetworkFilterRule
import com.leapsea.aibrowser.domain.adblock.NetworkFilterEngine
import com.leapsea.aibrowser.domain.adblock.NetworkFilterAction
import com.leapsea.aibrowser.domain.adblock.USER_NETWORK_FILTER_SOURCE
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRulePolicy
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRule
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRuleAction
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRuleScope
import com.leapsea.aibrowser.domain.plugin.PluginCapability
import com.leapsea.aibrowser.domain.plugin.PluginRegistry
import com.leapsea.aibrowser.domain.plugin.PluginResourceType

/**
 * 把已启用插件和用户 URL/域名快照合并为单个不可变匹配引擎。
 * 订阅（ABP 语法）由 [AdBlockFilterSetProvider] 单独编译，组合时用户规则仍然优先。
 * 规则提供者由组合根注入，编译器不依赖 Android 存储实现。
 * 关闭网络过滤插件时不读取用户快照，开关语义在单一边界生效。
 */
class PluginNetworkFilterCompiler(
    private val userRules: () -> List<UserNetworkFilterRule> = { emptyList() },
) {
    fun compile(
        registry: PluginRegistry,
        enabledPluginIds: Set<String>,
    ): NetworkFilterEngine {
        // 只有设置页所控制的网络过滤插件全部开启时，才装载用户规则。
        val networkPluginIds = registry.withCapability(PluginCapability.NETWORK_FILTER)
            .mapTo(linkedSetOf()) { it.manifest.id }
        val activeUserRules = if (
            networkPluginIds.isNotEmpty() && networkPluginIds.all(enabledPluginIds::contains)
        ) userRules().filter(UserNetworkFilterRule::enabled) else emptyList()
        val compiled = buildList {
            // 插件资源先经过包验证和 JSON 解码，请求线程只消费编译结果。
            registry.withCapability(PluginCapability.NETWORK_FILTER)
                .filter { it.manifest.id in enabledPluginIds }
                .forEach { packageValue ->
                    var sourceOrder = 0
                    val pluginRuleIds = linkedSetOf<String>()
                    packageValue.manifest.resources
                        .filter { it.type == PluginResourceType.NETWORK_RULES }
                        .forEach { descriptor ->
                            val bytes = packageValue.resource(descriptor)
                                ?: throw AppError.InvalidInput("已校验插件资源缺失")
                            val definitions = NetworkFilterRuleJsonCodec.decode(bytes.toString(Charsets.UTF_8))
                            definitions.forEach { definition ->
                                if (!pluginRuleIds.add(definition.id)) {
                                    throw AppError.InvalidInput("网络过滤插件包含重复规则 id")
                                }
                                add(
                                    CompiledNetworkFilterRule(
                                        pluginId = packageValue.manifest.id,
                                        ruleId = definition.id,
                                        action = definition.action,
                                        requestHostSuffix = definition.requestHostSuffix,
                                        allowedTopFrameHosts = packageValue.manifest.allowedHosts,
                                        priority = packageValue.manifest.priority,
                                        sourceOrder = sourceOrder++,
                                    )
                                )
                            }
                        }
                }
            // 用户明确添加的规则优先于插件和订阅规则，但仍受引擎的主页放行约束。
            activeUserRules.asSequence()
                // 持久化结果再次规范化，损坏数据会失败开放而非影响页面。
                .mapNotNull(UserNetworkFilterRulePolicy::normalize)
                .distinctBy(UserNetworkFilterRule::key)
                // 稳定排序使同一快照生成可重现的规则 ID 与决策顺序。
                .sortedBy(UserNetworkFilterRule::key)
                .forEachIndexed { sourceOrder, rule ->
                    val host = when (rule.scope) {
                        UserNetworkFilterRuleScope.HOST -> rule.value
                        UserNetworkFilterRuleScope.URL -> UserNetworkFilterRulePolicy.hostForUrl(rule.value)
                    } ?: return@forEachIndexed
                    add(
                        CompiledNetworkFilterRule(
                            pluginId = USER_NETWORK_FILTER_SOURCE,
                            ruleId = "user-$sourceOrder",
                            action = when (rule.action) {
                                UserNetworkFilterRuleAction.BLOCK -> NetworkFilterAction.BLOCK
                                UserNetworkFilterRuleAction.ALLOW -> NetworkFilterAction.ALLOW
                            },
                            requestHostSuffix = host,
                            allowedTopFrameHosts = setOf("*"),
                            priority = USER_RULE_PRIORITY,
                            sourceOrder = sourceOrder,
                            requestUrlExact = rule.value.takeIf { rule.scope == UserNetworkFilterRuleScope.URL },
                        )
                    )
                }
        }
        return NetworkFilterEngine(compiled)
    }

    private companion object {
        const val USER_RULE_PRIORITY = Int.MAX_VALUE
    }
}
