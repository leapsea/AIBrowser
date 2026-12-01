package com.leapsea.aibrowser.domain.moretoolbar

/**
 * 弹出工具栏目录来自应用资源，用户配置只保存稳定 id、顺序与启用状态。
 * 因此资源升级可以增加新工具，而不会覆盖用户已经排好的工具。
 */
data class MoreToolbarToolDefinition(
    val id: String,
    val viewIdResourceName: String,
    val labelResourceName: String,
    val iconResourceName: String,
    val kind: MoreToolbarToolKind,
    val enabledByDefault: Boolean,
    val required: Boolean = false,
)

enum class MoreToolbarToolKind { ACTION, TOGGLE }

data class MoreToolbarCatalog(
    val schemaVersion: Int,
    val columns: Int,
    val tools: List<MoreToolbarToolDefinition>,
) {
    init {
        require(schemaVersion > 0)
        require(columns > 0)
        require(tools.isNotEmpty())
        require(tools.map { it.id }.distinct().size == tools.size) { "Duplicate toolbar tool id" }
    }
}

data class MoreToolbarConfiguration(
    val orderedToolIds: List<String>,
    val enabledToolIds: Set<String>,
) {
    fun enabledTools(catalog: MoreToolbarCatalog): List<MoreToolbarToolDefinition> {
        val definitions = catalog.tools.associateBy { it.id }
        return orderedToolIds.mapNotNull(definitions::get).filter { it.id in enabledToolIds }
    }

    fun disabledTools(catalog: MoreToolbarCatalog): List<MoreToolbarToolDefinition> {
        val definitions = catalog.tools.associateBy { it.id }
        return orderedToolIds.mapNotNull(definitions::get).filterNot { it.id in enabledToolIds }
    }
}

interface MoreToolbarCatalogProvider {
    fun load(): MoreToolbarCatalog
}

interface MoreToolbarConfigurationRepository {
    fun load(catalog: MoreToolbarCatalog): MoreToolbarConfiguration
    fun save(configuration: MoreToolbarConfiguration)
}

/**
 * 合并新版目录与旧用户布局，并始终保留至少一个可用工具。
 * 旧目录中已移除的 ID 只在读取时过滤，不要求清空用户其他排序。
 * 新工具按目录默认值加入旧配置；用户保存过的新工具开关继续优先。
 */
object MoreToolbarConfigurationPolicy {
    fun reconcile(
        catalog: MoreToolbarCatalog,
        savedOrder: List<String>?,
        savedEnabled: Set<String>?,
    ): MoreToolbarConfiguration {
        val knownIds = catalog.tools.map { it.id }
        val knownSet = knownIds.toSet()
        val order = buildList {
            savedOrder.orEmpty().filterTo(this) { it in knownSet && it !in this }
            knownIds.filterTo(this) { it !in this }
        }
        val enabled = when (savedEnabled) {
            null -> catalog.tools.filter { it.enabledByDefault }.mapTo(linkedSetOf()) { it.id }
            else -> savedEnabled.filterTo(linkedSetOf()) { it in knownSet }.apply {
                // 新版本目录中的默认工具仍需对旧布局可见；已保存的新工具禁用状态保持原样。
                // savedOrder 记录当时完整目录，因此可用它区分“尚未出现”和“明确禁用”。
                catalog.tools.filter { it.enabledByDefault && it.id !in savedOrder.orEmpty() }
                    .forEach { add(it.id) }
            }
        }
        enabled += catalog.tools.filter { it.required }.map { it.id }
        if (enabled.isEmpty()) enabled += order.first()
        return MoreToolbarConfiguration(order, enabled)
    }

    fun move(
        configuration: MoreToolbarConfiguration,
        toolId: String,
        enabled: Boolean,
        beforeToolId: String? = null,
    ): MoreToolbarConfiguration {
        require(toolId in configuration.orderedToolIds)
        if (!enabled && configuration.enabledToolIds == setOf(toolId)) return configuration

        val order = configuration.orderedToolIds.toMutableList().apply {
            remove(toolId)
            val targetIndex = beforeToolId?.let(::indexOf)?.takeIf { it >= 0 } ?: size
            add(targetIndex, toolId)
        }
        val enabledIds = configuration.enabledToolIds.toMutableSet().apply {
            if (enabled) add(toolId) else remove(toolId)
        }
        return MoreToolbarConfiguration(order, enabledIds)
    }
}
