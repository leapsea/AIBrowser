package com.leapsea.aibrowser.data.plugin

import com.leapsea.aibrowser.core.AppError
import com.leapsea.aibrowser.domain.plugin.PluginCapability
import com.leapsea.aibrowser.domain.plugin.PluginManifest
import com.leapsea.aibrowser.domain.plugin.PluginResourceDescriptor
import com.leapsea.aibrowser.domain.plugin.PluginResourceType
import com.leapsea.aibrowser.domain.plugin.VerifiedPluginPackage
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** 严格解码纯数据插件包，绝不加载类或执行包内脚本。 */
object PluginCatalogJsonCodec {
    const val ENGINE_VERSION = 1
    const val DEFAULT_INDEX_PATH = "plugins/catalog_v1.json"
    private const val MAX_PLUGINS = 32
    private const val MAX_INDEX_BYTES = 64 * 1024
    private const val MAX_MANIFEST_BYTES = 64 * 1024
    private const val MAX_RESOURCES_PER_PLUGIN = 8
    private const val MAX_RESOURCE_BYTES = 512 * 1024
    private const val MAX_TOTAL_RESOURCE_BYTES = 2 * 1024 * 1024

    fun decode(indexJson: String, resourceLoader: (String) -> ByteArray): List<VerifiedPluginPackage> {
        if (indexJson.toByteArray(Charsets.UTF_8).size !in 1..MAX_INDEX_BYTES) {
            throw invalid("插件目录大小无效")
        }
        val root = parseObject(indexJson, "插件目录 JSON 无效")
        root.requireOnlyKeys("插件目录", INDEX_FIELDS)
        if (root.requireInt("schemaVersion") != 1) throw invalid("不支持的插件目录版本")
        val paths = root.requireArray("plugins").toStringList("插件 manifest 路径")
        if (paths.size > MAX_PLUGINS) throw invalid("插件数量超出限制")
        if (paths.toSet().size != paths.size) throw invalid("插件目录包含重复 manifest 路径")

        var totalResourceBytes = 0
        val packages = paths.map { path ->
            validateAssetPath(path, "manifest")
            val manifestBytes = loadBounded(resourceLoader, path, MAX_MANIFEST_BYTES, "manifest")
            val manifest = decodeManifest(manifestBytes.toString(Charsets.UTF_8))
            val resources = linkedMapOf<String, ByteArray>()
            manifest.resources.forEach { descriptor ->
                val bytes = loadBounded(
                    resourceLoader,
                    descriptor.assetPath,
                    MAX_RESOURCE_BYTES,
                    "插件资源 ${descriptor.id}",
                )
                totalResourceBytes += bytes.size
                if (totalResourceBytes > MAX_TOTAL_RESOURCE_BYTES) throw invalid("插件资源总大小超出限制")
                val actual = bytes.sha256()
                if (actual != descriptor.sha256) throw invalid("插件资源 ${descriptor.id} 校验失败")
                resources[descriptor.id] = bytes.copyOf()
            }
            VerifiedPluginPackage(manifest, resources)
        }
        if (packages.map { it.manifest.id }.toSet().size != packages.size) {
            throw invalid("插件目录包含重复插件 id")
        }
        return packages
    }

    internal fun decodeManifest(json: String): PluginManifest {
        val root = parseObject(json, "插件 manifest JSON 无效")
        root.requireOnlyKeys("插件 manifest", MANIFEST_FIELDS)
        val schemaVersion = root.requireInt("schemaVersion")
        if (schemaVersion != 1) throw invalid("不支持的插件 manifest 版本")
        val id = root.requireString("id", PLUGIN_ID_PATTERN)
        val version = root.requireInt("version").also { if (it <= 0) throw invalid("插件版本无效") }
        val minEngineVersion = root.requireInt("minEngineVersion").also {
            if (it !in 1..ENGINE_VERSION) throw invalid("插件需要更高版本的运行时")
        }
        val displayName = root.requireString("displayName").also {
            if (it.length > 80 || it.any(Char::isISOControl)) throw invalid("插件名称无效")
        }
        val capabilities = root.requireArray("capabilities").toStringList("插件能力").map { value ->
            PluginCapability.fromWireName(value) ?: throw invalid("插件包含未知能力")
        }.toSet()
        if (capabilities.isEmpty()) throw invalid("插件至少需要一项能力")
        val allowedHosts = root.requireArray("allowedHosts").toStringList("插件 host 权限").map { host ->
            host.lowercase().also(::validateHostPermission)
        }.toSet()
        if (allowedHosts.isEmpty()) throw invalid("插件 host 权限不能为空")
        val priority = root.requireInt("priority").also {
            if (it !in -1_000..1_000) throw invalid("插件优先级无效")
        }
        val resources = decodeResources(root.requireArray("resources"))
        validateCapabilityResources(capabilities, resources)
        return PluginManifest(
            schemaVersion = schemaVersion,
            id = id,
            version = version,
            minEngineVersion = minEngineVersion,
            displayName = displayName,
            capabilities = capabilities,
            allowedHosts = allowedHosts,
            priority = priority,
            resources = resources,
        )
    }

    private fun decodeResources(array: JSONArray): List<PluginResourceDescriptor> {
        if (array.length() !in 1..MAX_RESOURCES_PER_PLUGIN) throw invalid("插件资源数量无效")
        val resources = List(array.length()) { index ->
            val item = runCatching { array.getJSONObject(index) }
                .getOrElse { throw invalid("插件资源描述无效") }
            item.requireOnlyKeys("插件资源", RESOURCE_FIELDS)
            val path = item.requireString("path").also { validateAssetPath(it, "资源") }
            PluginResourceDescriptor(
                id = item.requireString("id", RESOURCE_ID_PATTERN),
                type = PluginResourceType.fromWireName(item.requireString("type"))
                    ?: throw invalid("插件资源类型无效"),
                assetPath = path,
                sha256 = item.requireString("sha256", SHA_256_PATTERN).lowercase(),
            )
        }
        if (resources.map { it.id }.toSet().size != resources.size) throw invalid("插件资源 id 重复")
        if (resources.map { it.assetPath }.toSet().size != resources.size) throw invalid("插件资源路径重复")
        return resources
    }

    private fun validateCapabilityResources(
        capabilities: Set<PluginCapability>,
        resources: List<PluginResourceDescriptor>,
    ) {
        val resourceTypes = resources.map { it.type }.toSet()
        val required = capabilities.map { capability ->
            when (capability) {
                PluginCapability.NETWORK_FILTER -> PluginResourceType.NETWORK_RULES
                PluginCapability.COSMETIC_FILTER -> PluginResourceType.COSMETIC_RULES
                PluginCapability.PAGE_AUTOMATION,
                PluginCapability.SCHEDULED_AUTOMATION,
                -> PluginResourceType.AUTOMATION_WORKFLOW
            }
        }.toSet()
        if (!resourceTypes.containsAll(required)) throw invalid("插件能力缺少对应资源")
        if (!required.containsAll(resourceTypes)) throw invalid("插件资源超出已声明能力")
    }

    private fun validateAssetPath(path: String, description: String) {
        if (
            !path.startsWith("plugins/") ||
            path.length > 240 ||
            !ASSET_PATH_PATTERN.matches(path) ||
            path.split('/').any { it.isBlank() || it == "." || it == ".." }
        ) {
            throw invalid("插件 $description 路径无效")
        }
    }

    private fun validateHostPermission(host: String) {
        if (host != "*" && !HOST_PERMISSION_PATTERN.matches(host)) throw invalid("插件 host 权限无效")
    }

    private fun loadBounded(
        loader: (String) -> ByteArray,
        path: String,
        maxBytes: Int,
        description: String,
    ): ByteArray {
        val bytes = runCatching { loader(path) }.getOrElse { throw invalid("无法加载$description") }
        if (bytes.isEmpty() || bytes.size > maxBytes) throw invalid("$description 大小无效")
        return bytes
    }

    private fun parseObject(json: String, message: String): JSONObject = runCatching { JSONObject(json) }
        .getOrElse { throw invalid(message) }

    private fun JSONObject.requireOnlyKeys(description: String, expected: Set<String>) {
        if (keys().asSequence().toSet() != expected) throw invalid("$description 字段不受支持")
    }

    private fun JSONObject.requireString(name: String, pattern: Regex? = null): String {
        val value = opt(name)
        if (value !is String || value.isBlank() || (pattern != null && !pattern.matches(value))) {
            throw invalid("$name 字段无效")
        }
        return value
    }

    private fun JSONObject.requireInt(name: String): Int {
        val value = opt(name)
        return value as? Int ?: throw invalid("$name 必须是整数")
    }

    private fun JSONObject.requireArray(name: String): JSONArray =
        opt(name) as? JSONArray ?: throw invalid("$name 必须是数组")

    private fun JSONArray.toStringList(description: String): List<String> = List(length()) { index ->
        opt(index) as? String ?: throw invalid("$description 必须是字符串")
    }

    private fun ByteArray.sha256(): String = MessageDigest.getInstance("SHA-256")
        .digest(this)
        .joinToString("") { "%02x".format(it) }

    private fun invalid(message: String) = AppError.InvalidInput(message)

    private val INDEX_FIELDS = setOf("schemaVersion", "plugins")
    private val MANIFEST_FIELDS = setOf(
        "schemaVersion",
        "id",
        "version",
        "minEngineVersion",
        "displayName",
        "capabilities",
        "allowedHosts",
        "priority",
        "resources",
    )
    private val RESOURCE_FIELDS = setOf("id", "type", "path", "sha256")
    private val PLUGIN_ID_PATTERN = Regex("[a-z][a-z0-9]*(?:\\.[a-z0-9][a-z0-9_-]*)+")
    private val RESOURCE_ID_PATTERN = Regex("[a-z][a-z0-9_-]{0,63}")
    private val SHA_256_PATTERN = Regex("[0-9A-Fa-f]{64}")
    private val ASSET_PATH_PATTERN = Regex("[A-Za-z0-9._/-]+")
    private val HOST_PERMISSION_PATTERN = Regex(
        "(?:\\*\\.)?(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+" +
            "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?",
    )
}
