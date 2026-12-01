package com.leapsea.aibrowser.domain.plugin

/** 进程内的不可变快照；更新目录会创建并原子发布新的注册表。 */
class PluginRegistry(packages: List<VerifiedPluginPackage>) {
    private val packagesById: Map<String, VerifiedPluginPackage>

    init {
        require(packages.map { it.manifest.id }.distinct().size == packages.size) {
            "Plugin ids must be unique"
        }
        packagesById = packages.associateBy { it.manifest.id }
    }

    fun all(): List<VerifiedPluginPackage> = packagesById.values
        .sortedWith(compareByDescending<VerifiedPluginPackage> { it.manifest.priority }.thenBy { it.manifest.id })

    fun find(id: String): VerifiedPluginPackage? = packagesById[id]

    fun withCapability(capability: PluginCapability): List<VerifiedPluginPackage> =
        all().filter { capability in it.manifest.capabilities }
}
