package com.leapsea.aibrowser.data.plugin

import com.leapsea.aibrowser.core.AppError
import com.leapsea.aibrowser.domain.plugin.PluginCapability
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class PluginCatalogJsonCodecTest {
    @Test
    fun `accepts an empty built in catalog before the first plugin is installed`() {
        assertEquals(emptyList<Any>(), PluginCatalogJsonCodec.decode("""{"schemaVersion":1,"plugins":[]}""") { error("unused") })
    }

    @Test
    fun `loads and verifies a declarative plugin package`() {
        val resource = """{"schemaVersion":1,"rules":[]}""".toByteArray()
        val files = mapOf(
            MANIFEST_PATH to manifest(resource.sha256()).toByteArray(),
            RESOURCE_PATH to resource,
        )

        val packageValue = PluginCatalogJsonCodec.decode(index(), files::getValue).single()

        assertEquals("org.leapsea.basic-filter", packageValue.manifest.id)
        assertEquals(setOf(PluginCapability.NETWORK_FILTER), packageValue.manifest.capabilities)
        assertEquals(setOf("*"), packageValue.manifest.allowedHosts)
        assertArrayEquals(resource, packageValue.resource("network"))
        packageValue.resource("network")!![0] = 0
        assertArrayEquals(resource, packageValue.resource("network"))
    }

    @Test(expected = AppError.InvalidInput::class)
    fun `rejects unknown manifest fields`() {
        val resource = byteArrayOf(1)
        val malicious = manifest(resource.sha256()).replace(
            "\"priority\":100,",
            "\"priority\":100,\"downloadDex\":true,",
        )
        PluginCatalogJsonCodec.decode(index()) { path ->
            if (path == MANIFEST_PATH) malicious.toByteArray() else resource
        }
    }

    @Test(expected = AppError.InvalidInput::class)
    fun `rejects resource path traversal`() {
        val resource = byteArrayOf(1)
        val malicious = manifest(resource.sha256()).replace(RESOURCE_PATH, "plugins/../private.bin")
        PluginCatalogJsonCodec.decode(index()) { path ->
            if (path == MANIFEST_PATH) malicious.toByteArray() else resource
        }
    }

    @Test(expected = AppError.InvalidInput::class)
    fun `rejects resource hash mismatch`() {
        val resource = byteArrayOf(1)
        PluginCatalogJsonCodec.decode(index()) { path ->
            if (path == MANIFEST_PATH) manifest(ByteArray(32).sha256()).toByteArray() else resource
        }
    }

    @Test(expected = AppError.InvalidInput::class)
    fun `rejects unknown capability`() {
        val resource = byteArrayOf(1)
        val malicious = manifest(resource.sha256()).replace("network_filter", "arbitrary_code")
        PluginCatalogJsonCodec.decode(index()) { path ->
            if (path == MANIFEST_PATH) malicious.toByteArray() else resource
        }
    }

    @Test(expected = AppError.InvalidInput::class)
    fun `rejects a resource outside the declared capabilities`() {
        val resource = byteArrayOf(1)
        val malicious = manifest(resource.sha256())
            .replace("network_rules", "automation_workflow")
        PluginCatalogJsonCodec.decode(index()) { path ->
            if (path == MANIFEST_PATH) malicious.toByteArray() else resource
        }
    }

    @Test(expected = AppError.InvalidInput::class)
    fun `rejects malformed host permission`() {
        val resource = byteArrayOf(1)
        val malicious = manifest(resource.sha256()).replace("[\"*\"]", "[\"example..com\"]")
        PluginCatalogJsonCodec.decode(index()) { path ->
            if (path == MANIFEST_PATH) malicious.toByteArray() else resource
        }
    }

    @Test(expected = AppError.InvalidInput::class)
    fun `rejects duplicate plugin ids`() {
        val resource = byteArrayOf(1)
        val duplicateIndex = """{"schemaVersion":1,"plugins":["$MANIFEST_PATH","plugins/copy/manifest.json"]}"""
        PluginCatalogJsonCodec.decode(duplicateIndex) { path ->
            if (path.endsWith("manifest.json")) manifest(resource.sha256()).toByteArray() else resource
        }
    }

    @Test(expected = AppError.InvalidInput::class)
    fun `rejects unsupported engine version`() {
        val resource = byteArrayOf(1)
        val future = manifest(resource.sha256()).replace("\"minEngineVersion\":1", "\"minEngineVersion\":2")
        PluginCatalogJsonCodec.decode(index()) { path ->
            if (path == MANIFEST_PATH) future.toByteArray() else resource
        }
    }

    private fun index(): String = """{"schemaVersion":1,"plugins":["$MANIFEST_PATH"]}"""

    private fun manifest(sha256: String): String = """
        {
          "schemaVersion":1,
          "id":"org.leapsea.basic-filter",
          "version":1,
          "minEngineVersion":1,
          "displayName":"Basic filter",
          "capabilities":["network_filter"],
          "allowedHosts":["*"],
          "priority":100,
          "resources":[{
            "id":"network",
            "type":"network_rules",
            "path":"$RESOURCE_PATH",
            "sha256":"$sha256"
          }]
        }
    """.trimIndent()

    private fun ByteArray.sha256(): String = MessageDigest.getInstance("SHA-256")
        .digest(this)
        .joinToString("") { "%02x".format(it) }

    private companion object {
        const val MANIFEST_PATH = "plugins/basic/manifest.json"
        const val RESOURCE_PATH = "plugins/basic/network_rules.json"
    }
}
