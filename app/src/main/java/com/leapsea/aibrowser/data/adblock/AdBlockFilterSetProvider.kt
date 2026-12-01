package com.leapsea.aibrowser.data.adblock

import com.leapsea.aibrowser.core.AppLogger
import com.leapsea.aibrowser.domain.adblock.AbpCosmeticFilterIndex
import com.leapsea.aibrowser.domain.adblock.AbpCosmeticRule
import com.leapsea.aibrowser.domain.adblock.AbpFilterParser
import com.leapsea.aibrowser.domain.adblock.AbpNetworkFilterEngine
import com.leapsea.aibrowser.domain.adblock.AbpNetworkRule
import com.leapsea.aibrowser.domain.adblock.AdBlockFilterSet
import com.leapsea.aibrowser.domain.adblock.AdBlockSubscriptionRepository
import com.leapsea.aibrowser.domain.adblock.CosmeticFilterEngine
import com.leapsea.aibrowser.domain.adblock.NetworkFilterEngine
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRule
import com.leapsea.aibrowser.domain.plugin.PluginCapability
import com.leapsea.aibrowser.domain.plugin.PluginRegistry

/**
 * 进程级广告过滤快照提供者：按编译输入计算修订号，输入不变时直接复用上一份快照。
 *
 * 修订号只读取轻量状态（插件开关、用户规则、订阅元数据修订号），编译才读取订阅正文。
 * [current] 会阻塞 I/O 与解析，必须在后台线程调用；结果跨 Activity 重建复用，
 * 主题或语言切换导致的 recreate 不会重新解析数 MB 的订阅。
 * 订阅与用户规则共用“广告过滤”总开关：网络过滤插件未全部启用时只编译空的订阅部分。
 */
class AdBlockFilterSetProvider(
    private val pluginRegistry: () -> PluginRegistry,
    private val enabledPluginIds: () -> Set<String>,
    private val activeUserRules: () -> List<UserNetworkFilterRule>,
    private val subscriptions: AdBlockSubscriptionRepository,
    private val networkCompiler: PluginNetworkFilterCompiler,
    private val cosmeticCompiler: PluginCosmeticFilterCompiler,
) {
    private val lock = Any()
    @Volatile private var cached: AdBlockFilterSet? = null

    /** 已编译的快照（可能为 null）；主线程可安全读取，不触发 I/O。 */
    fun cachedOrNull(): AdBlockFilterSet? = cached

    fun current(): AdBlockFilterSet = synchronized(lock) {
        // 以下读取均为轻量偏好或小型元数据，修订号计算不触碰规则正文。
        val enabledIds = enabledPluginIds()
        val registry = pluginRegistry()
        val networkPluginIds = registry.withCapability(PluginCapability.NETWORK_FILTER).map { it.manifest.id }
        val filteringEnabled = networkPluginIds.isNotEmpty() && networkPluginIds.all(enabledIds::contains)
        val revision = buildString {
            append(enabledIds.sorted().joinToString(","))
            append('|').append(activeUserRules().hashCode())
            append('|').append(if (filteringEnabled) subscriptions.revision() else 0L)
        }
        // 修订号相同直接复用，Activity 重建或多次 onRestart 都不会重复解析。
        cached?.takeIf { it.revision == revision }?.let { return@synchronized it }
        // 编译整体失败时退回空快照，页面保持可用而不是崩溃。
        val compiled = runCatching { compile(revision, registry, enabledIds, filteringEnabled) }
            .getOrElse { error ->
                AppLogger.error("Unable to compile ad-block filters", error)
                AdBlockFilterSet.disabled()
            }
        cached = compiled
        compiled
    }

    private fun compile(
        revision: String,
        registry: PluginRegistry,
        enabledIds: Set<String>,
        filteringEnabled: Boolean,
    ): AdBlockFilterSet {
        val primary = runCatching { networkCompiler.compile(registry, enabledIds) }.getOrElse { error ->
            AppLogger.error("Unable to compile ad-block plugins", error)
            NetworkFilterEngine.disabled()
        }
        val pluginCosmetic = runCatching { cosmeticCompiler.compile(registry, enabledIds) }.getOrElse { error ->
            AppLogger.error("Unable to compile cosmetic plugins", error)
            CosmeticFilterEngine.disabled()
        }
        // 各订阅的规则合并进同一个引擎，sourceIndex 区分命中来源。
        val networkRules = ArrayList<AbpNetworkRule>()
        val cosmeticRules = ArrayList<AbpCosmeticRule>()
        val ids = ArrayList<String>()
        if (filteringEnabled) {
            // 只解析启用的订阅；停用订阅的正文保留在磁盘但不进入内存。
            subscriptions.all().filter { it.enabled }.forEach { subscription ->
                val content = subscriptions.readRules(subscription.id) ?: return@forEach
                // 单个订阅解析失败只跳过该订阅，不影响其他来源。
                runCatching { AbpFilterParser.parse(content, sourceIndex = ids.size) }
                    .onSuccess { parsed ->
                        ids += subscription.id
                        networkRules += parsed.networkRules
                        cosmeticRules += parsed.cosmeticRules
                    }
                    .onFailure { AppLogger.error("Unable to parse ad-block subscription", it) }
            }
        }
        return AdBlockFilterSet(
            revision = revision,
            primary = primary,
            subscriptions = AbpNetworkFilterEngine(networkRules),
            subscriptionIds = ids,
            pluginCosmetic = pluginCosmetic,
            subscriptionCosmetic = AbpCosmeticFilterIndex(cosmeticRules),
        )
    }
}
