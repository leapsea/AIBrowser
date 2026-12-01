package com.leapsea.aibrowser.domain.model

import java.net.URI

/** 未来用户主动下载流程可提供的模型的不可变、已校验元数据。 */
data class ModelCatalog(
    val schemaVersion: Int,
    val countryLookupUrl: URI,
    val models: List<DownloadableModel>,
)

data class DownloadableModel(
    val id: String,
    val version: String,
    val runtime: String,
    /** 模型上下文容量；未来的运行时可以有意配置更小的窗口。 */
    val contextLengthTokens: Int,
    val size: Long,
    val sha256: String,
    val license: String,
    val defaultUrl: URI,
    val cnFallbackUrl: URI?,
)

interface ModelCatalogProvider {
    fun load(): ModelCatalog
}
