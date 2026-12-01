package com.leapsea.aibrowser.data.model

import android.content.Context
import com.leapsea.aibrowser.core.AppError
import com.leapsea.aibrowser.domain.model.DownloadableModel
import com.leapsea.aibrowser.domain.model.ModelCatalog
import com.leapsea.aibrowser.domain.model.ModelCatalogProvider
import java.net.URI
import org.json.JSONArray
import org.json.JSONObject

/** 读取随 APK 内置、带白名单的模型目录；既不下载模型，也不初始化运行时。 */
class AssetModelCatalogProvider(
    private val context: Context,
    private val assetPath: String = DEFAULT_ASSET_PATH,
) : ModelCatalogProvider {
    override fun load(): ModelCatalog =
        parse(
            runCatching { context.assets.open(assetPath).bufferedReader().use { it.readText() } }
                .getOrElse { throw AppError.InvalidInput("无法加载内置模型目录") },
        )

    companion object {
        const val DEFAULT_ASSET_PATH = "models/model_catalog_v1.json"

        internal fun parse(json: String): ModelCatalog {
            val root = runCatching { JSONObject(json) }
                .getOrElse { throw AppError.InvalidInput("模型目录 JSON 无效") }
            root.requireOnlyKeys("模型目录", ROOT_FIELDS)
            val schemaVersion = root.requireInt("schemaVersion")
            if (schemaVersion != 1) throw AppError.InvalidInput("不支持的模型目录版本")
            val countryLookupUrl = root.requireUri("countryLookupUrl", COUNTRY_LOOKUP_HOST, requireGguf = false)
            if (countryLookupUrl.toString() != COUNTRY_LOOKUP_URL) {
                throw AppError.InvalidInput("国家查询地址不受支持")
            }
            val models = root.requireArray("models").parseModels()
            if (models.isEmpty()) throw AppError.InvalidInput("模型目录不能为空")
            if (models.map(DownloadableModel::id).toSet().size != models.size) {
                throw AppError.InvalidInput("模型目录包含重复模型 id")
            }
            return ModelCatalog(schemaVersion, countryLookupUrl, models)
        }

        private fun JSONArray.parseModels(): List<DownloadableModel> =
            List(length()) { index ->
                val model = runCatching { getJSONObject(index) }
                    .getOrElse { throw AppError.InvalidInput("模型目录第 ${index + 1} 项无效") }
                model.requireOnlyKeys("模型目录第 ${index + 1} 项", MODEL_FIELDS)
                DownloadableModel(
                    id = model.requireString("id", ID_PATTERN),
                    version = model.requireString("version", VERSION_PATTERN),
                    runtime = model.requireString("runtime").also {
                        if (it != LLAMA_CPP_RUNTIME) throw AppError.InvalidInput("仅支持 llama.cpp 模型")
                    },
                    contextLengthTokens = model.requireInt("contextLengthTokens").also {
                        if (it !in 1..MAX_CONTEXT_TOKENS) throw AppError.InvalidInput("模型上下文长度无效")
                    },
                    size = model.requireLong("size").also {
                        if (it !in 1L..MAX_MODEL_SIZE_BYTES) throw AppError.InvalidInput("模型大小无效")
                    },
                    sha256 = model.requireString("sha256", SHA_256_PATTERN).lowercase(),
                    license = model.requireString("license", LICENSE_PATTERN),
                    defaultUrl = model.requireUri("defaultUrl", HUGGING_FACE_HOST, requireGguf = true),
                    cnFallbackUrl = model.requireOptionalUri("cnFallbackUrl", MODELSCOPE_HOST, requireGguf = true),
                )
            }

        private fun JSONObject.requireOnlyKeys(description: String, expected: Set<String>) {
            val actual = keys().asSequence().toSet()
            if (actual != expected) throw AppError.InvalidInput("$description 字段不受支持")
        }

        private fun JSONObject.requireString(name: String, pattern: Regex? = null): String {
            val value = opt(name)
            if (value !is String || value.isBlank() || (pattern != null && !pattern.matches(value))) {
                throw AppError.InvalidInput("$name 字段无效")
            }
            return value
        }

        private fun JSONObject.requireInt(name: String): Int {
            val value = opt(name)
            if (value !is Int) throw AppError.InvalidInput("$name 必须是整数")
            return value
        }

        private fun JSONObject.requireLong(name: String): Long {
            val value = opt(name)
            return when (value) {
                is Int -> value.toLong()
                is Long -> value
                else -> throw AppError.InvalidInput("$name 必须是整数")
            }
        }

        private fun JSONObject.requireArray(name: String): JSONArray {
            val value = opt(name)
            return value as? JSONArray ?: throw AppError.InvalidInput("$name 必须是数组")
        }

        private fun JSONObject.requireUri(name: String, host: String, requireGguf: Boolean): URI =
            parseUri(requireString(name), name, host, requireGguf)

        private fun JSONObject.requireOptionalUri(name: String, host: String, requireGguf: Boolean): URI? {
            if (isNull(name)) return null
            return parseUri(requireString(name), name, host, requireGguf)
        }

        private fun parseUri(value: String, name: String, host: String, requireGguf: Boolean): URI {
            val uri = runCatching { URI(value) }
                .getOrElse { throw AppError.InvalidInput("$name 地址无效") }
            if (
                uri.scheme != "https" ||
                uri.host != host ||
                uri.port != -1 ||
                uri.userInfo != null ||
                uri.fragment != null ||
                uri.path.isNullOrBlank() ||
                (requireGguf && !uri.path.endsWith(".gguf"))
            ) {
                throw AppError.InvalidInput("$name 地址不受支持")
            }
            if (requireGguf && host == HUGGING_FACE_HOST && !HUGGING_FACE_PATH_PATTERN.matches(uri.path)) {
                throw AppError.InvalidInput("$name 必须是 Qwen 的不可变 Hugging Face 地址")
            }
            if (requireGguf && host == MODELSCOPE_HOST && !uri.path.startsWith(MODELSCOPE_QWEN_PATH_PREFIX)) {
                throw AppError.InvalidInput("$name 必须是 Qwen 的官方 ModelScope 地址")
            }
            return uri
        }

        private const val COUNTRY_LOOKUP_URL = "https://api.country.is/"
        private const val COUNTRY_LOOKUP_HOST = "api.country.is"
        private const val HUGGING_FACE_HOST = "huggingface.co"
        private const val MODELSCOPE_HOST = "www.modelscope.cn"
        private const val LLAMA_CPP_RUNTIME = "llama.cpp"
        private const val MAX_CONTEXT_TOKENS = 131_072
        private const val MAX_MODEL_SIZE_BYTES = 16L * 1024L * 1024L * 1024L
        private val ROOT_FIELDS = setOf("schemaVersion", "countryLookupUrl", "models")
        private val MODEL_FIELDS = setOf(
            "id",
            "version",
            "runtime",
            "contextLengthTokens",
            "size",
            "sha256",
            "license",
            "defaultUrl",
            "cnFallbackUrl",
        )
        private val ID_PATTERN = Regex("[a-z0-9][a-z0-9.-]{0,127}")
        private val VERSION_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._+-]{0,63}")
        private val SHA_256_PATTERN = Regex("[0-9A-Fa-f]{64}")
        private val LICENSE_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9.+-]{1,63}")
        private val HUGGING_FACE_PATH_PATTERN = Regex(
            "/Qwen/Qwen2\\.5-0\\.5B-Instruct-GGUF/resolve/[0-9a-f]{40}/[^/]+\\.gguf",
        )
        private const val MODELSCOPE_QWEN_PATH_PREFIX =
            "/models/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/"
    }
}
