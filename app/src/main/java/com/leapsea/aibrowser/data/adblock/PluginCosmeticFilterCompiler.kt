package com.leapsea.aibrowser.data.adblock

import com.leapsea.aibrowser.core.AppError
import com.leapsea.aibrowser.domain.adblock.CompiledCosmeticFilterRule
import com.leapsea.aibrowser.domain.adblock.CosmeticFilterEngine
import com.leapsea.aibrowser.domain.plugin.PluginCapability
import com.leapsea.aibrowser.domain.plugin.PluginRegistry
import com.leapsea.aibrowser.domain.plugin.PluginResourceType

class PluginCosmeticFilterCompiler {
    fun compile(registry: PluginRegistry, enabledPluginIds: Set<String>): CosmeticFilterEngine {
        val compiled = buildList {
            registry.withCapability(PluginCapability.COSMETIC_FILTER)
                .filter { it.manifest.id in enabledPluginIds }
                .forEach { packageValue ->
                    var sourceOrder = 0
                    val pluginRuleIds = linkedSetOf<String>()
                    packageValue.manifest.resources
                        .filter { it.type == PluginResourceType.COSMETIC_RULES }
                        .forEach { descriptor ->
                            val bytes = packageValue.resource(descriptor)
                                ?: throw AppError.InvalidInput("已校验插件资源缺失")
                            CosmeticFilterRuleJsonCodec.decode(bytes.toString(Charsets.UTF_8)).forEach { definition ->
                                if (!pluginRuleIds.add(definition.id)) {
                                    throw AppError.InvalidInput("外观过滤插件包含重复规则 id")
                                }
                                if (!packageValue.manifest.allowedHosts.permits(definition.topFrameHostSuffix)) {
                                    throw AppError.InvalidInput("外观过滤规则超出插件 host 权限")
                                }
                                add(
                                    CompiledCosmeticFilterRule(
                                        pluginId = packageValue.manifest.id,
                                        ruleId = definition.id,
                                        topFrameHostSuffix = definition.topFrameHostSuffix,
                                        selector = definition.selector,
                                        priority = packageValue.manifest.priority,
                                        sourceOrder = sourceOrder++,
                                    ),
                                )
                            }
                        }
                }
        }
        return CosmeticFilterEngine(compiled)
    }

    private fun Set<String>.permits(hostSuffix: String): Boolean = any { permission ->
        permission == "*" ||
            permission == hostSuffix ||
            permission.removePrefix("*.").let { suffix ->
                permission.startsWith("*.") && (hostSuffix == suffix || hostSuffix.endsWith(".$suffix"))
            }
    }
}
