package com.leapsea.aibrowser.domain.plugin

import org.junit.Assert.assertEquals
import org.junit.Test

class PluginRegistryTest {
    @Test
    fun `orders matching packages by priority then id`() {
        val registry = PluginRegistry(
            listOf(packageValue("org.test.low", 1), packageValue("org.test.zed", 5), packageValue("org.test.alpha", 5))
        )

        assertEquals(
            listOf("org.test.alpha", "org.test.zed", "org.test.low"),
            registry.withCapability(PluginCapability.NETWORK_FILTER).map { it.manifest.id },
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects duplicate ids defensively`() {
        PluginRegistry(listOf(packageValue("org.test.same", 1), packageValue("org.test.same", 2)))
    }

    private fun packageValue(id: String, priority: Int): VerifiedPluginPackage = VerifiedPluginPackage(
        manifest = PluginManifest(
            schemaVersion = 1,
            id = id,
            version = 1,
            minEngineVersion = 1,
            displayName = id,
            capabilities = setOf(PluginCapability.NETWORK_FILTER),
            allowedHosts = setOf("*"),
            priority = priority,
            resources = listOf(
                PluginResourceDescriptor("network", PluginResourceType.NETWORK_RULES, "plugins/test/rules.json", "0".repeat(64))
            ),
        ),
        resources = mapOf("network" to byteArrayOf()),
    )
}
