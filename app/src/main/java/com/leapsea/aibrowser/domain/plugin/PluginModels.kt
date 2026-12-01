package com.leapsea.aibrowser.domain.plugin

enum class PluginCapability(val wireName: String) {
    NETWORK_FILTER("network_filter"),
    COSMETIC_FILTER("cosmetic_filter"),
    PAGE_AUTOMATION("page_automation"),
    SCHEDULED_AUTOMATION("scheduled_automation");

    companion object {
        fun fromWireName(value: String): PluginCapability? = entries.firstOrNull { it.wireName == value }
    }
}

enum class PluginResourceType(val wireName: String) {
    NETWORK_RULES("network_rules"),
    COSMETIC_RULES("cosmetic_rules"),
    AUTOMATION_WORKFLOW("automation_workflow");

    companion object {
        fun fromWireName(value: String): PluginResourceType? = entries.firstOrNull { it.wireName == value }
    }
}

data class PluginResourceDescriptor(
    val id: String,
    val type: PluginResourceType,
    val assetPath: String,
    val sha256: String,
)

data class PluginManifest(
    val schemaVersion: Int,
    val id: String,
    val version: Int,
    val minEngineVersion: Int,
    val displayName: String,
    val capabilities: Set<PluginCapability>,
    val allowedHosts: Set<String>,
    val priority: Int,
    val resources: List<PluginResourceDescriptor>,
)

/** 资源字节已通过 manifest SHA-256 校验的插件包。 */
class VerifiedPluginPackage(
    val manifest: PluginManifest,
    resources: Map<String, ByteArray>,
) {
    private val verifiedResources = resources.mapValues { (_, bytes) -> bytes.copyOf() }

    fun resourceIds(): Set<String> = verifiedResources.keys.toSet()

    fun resource(id: String): ByteArray? = verifiedResources[id]?.copyOf()

    fun resource(descriptor: PluginResourceDescriptor): ByteArray? = resource(descriptor.id)
}

interface PluginCatalogProvider {
    fun load(): List<VerifiedPluginPackage>
}
