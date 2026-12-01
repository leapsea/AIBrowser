package com.leapsea.aibrowser.data.model

import com.leapsea.aibrowser.domain.model.DownloadableModel
import com.leapsea.aibrowser.domain.model.ModelCatalog
import java.net.URI

/** 在下载信任边界重新校验目录值，即使调用方自行构造了对象。 */
internal object ModelCatalogIntegrityPolicy {
    private const val COUNTRY_LOOKUP_URL = "https://api.country.is/"
    private const val HUGGING_FACE_HOST = "huggingface.co"
    private const val MODELSCOPE_HOST = "www.modelscope.cn"
    private const val LLAMA_CPP_RUNTIME = "llama.cpp"
    private const val MAX_CONTEXT_TOKENS = 131_072
    private const val MAX_MODEL_SIZE_BYTES = 16L * 1024L * 1024L * 1024L
    private val ID_PATTERN = Regex("[a-z0-9][a-z0-9.-]{0,127}")
    private val VERSION_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._+-]{0,63}")
    private val SHA_256_PATTERN = Regex("[0-9A-Fa-f]{64}")
    private val LICENSE_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9.+-]{1,63}")
    private val HUGGING_FACE_PATH_PATTERN = Regex(
        "/Qwen/Qwen2\\.5-0\\.5B-Instruct-GGUF/resolve/[0-9a-f]{40}/[^/]+\\.gguf",
    )
    private const val MODELSCOPE_QWEN_PATH_PREFIX =
        "/models/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/"

    fun isVerifiedCatalog(catalog: ModelCatalog): Boolean =
        catalog.schemaVersion == 1 &&
            catalog.countryLookupUrl.toString() == COUNTRY_LOOKUP_URL &&
            catalog.models.isNotEmpty() &&
            catalog.models.map(DownloadableModel::id).toSet().size == catalog.models.size &&
            catalog.models.all(::isVerifiedModel)

    fun isVerifiedModel(model: DownloadableModel): Boolean =
        ID_PATTERN.matches(model.id) &&
            VERSION_PATTERN.matches(model.version) &&
            model.runtime == LLAMA_CPP_RUNTIME &&
            model.contextLengthTokens in 1..MAX_CONTEXT_TOKENS &&
            model.size in 1L..MAX_MODEL_SIZE_BYTES &&
            SHA_256_PATTERN.matches(model.sha256) &&
            LICENSE_PATTERN.matches(model.license) &&
            isHuggingFaceSource(model.defaultUrl) &&
            (model.cnFallbackUrl == null || isModelScopeSource(model.cnFallbackUrl))

    private fun isHuggingFaceSource(uri: URI): Boolean =
        isStrictHttps(uri, HUGGING_FACE_HOST) &&
            HUGGING_FACE_PATH_PATTERN.matches(uri.path) &&
            (uri.rawQuery == null || uri.rawQuery == "download=true")

    private fun isModelScopeSource(uri: URI): Boolean =
        isStrictHttps(uri, MODELSCOPE_HOST) &&
            uri.rawQuery == null &&
            uri.path.startsWith(MODELSCOPE_QWEN_PATH_PREFIX) &&
            uri.path.endsWith(".gguf")

    private fun isStrictHttps(uri: URI, host: String): Boolean =
        uri.scheme == "https" &&
            uri.host == host &&
            uri.port == -1 &&
            uri.userInfo == null &&
            uri.fragment == null &&
            !uri.path.isNullOrBlank()
}
