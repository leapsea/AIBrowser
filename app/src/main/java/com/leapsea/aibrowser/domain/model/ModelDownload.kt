package com.leapsea.aibrowser.domain.model

import java.net.URI

/**
 * 下载由解析后的目录构造，而不是调用方随意输入的 URL。
 *
 * [sourceUrl] 必须与所选模型的某个目录来源完全一致。
 */
data class ModelDownloadRequest(
    val catalog: ModelCatalog,
    val modelId: String,
    val sourceUrl: URI,
)

sealed interface ModelDownloadResult {
    data class Downloaded(
        val modelId: String,
        val version: String,
        val fileName: String,
        val bytes: Long,
        val sha256: String,
    ) : ModelDownloadResult

    /** 已有的应用私有文件在使用前已与目录核对。 */
    data class AlreadyVerified(
        val modelId: String,
        val version: String,
        val fileName: String,
        val bytes: Long,
        val sha256: String,
    ) : ModelDownloadResult

    data class Failed(val error: ModelDownloadError) : ModelDownloadResult
}

sealed interface ModelDownloadError {
    data object Cancelled : ModelDownloadError
    data class InvalidRequest(val reason: String) : ModelDownloadError
    data class InsufficientStorage(val requiredBytes: Long, val availableBytes: Long) : ModelDownloadError
    data class RedirectRejected(val reason: String) : ModelDownloadError
    data class HttpStatus(val statusCode: Int) : ModelDownloadError
    data class ContentLengthMismatch(val expectedBytes: Long, val actualBytes: Long) : ModelDownloadError
    data class SizeMismatch(val expectedBytes: Long, val actualBytes: Long) : ModelDownloadError
    data class ChecksumMismatch(val expectedSha256: String, val actualSha256: String) : ModelDownloadError
    data class ExistingFileConflict(val fileName: String) : ModelDownloadError
    data class Network(val reason: String) : ModelDownloadError
    data class Storage(val reason: String) : ModelDownloadError
}

fun interface ModelDownloadCancellation {
    fun isCancelled(): Boolean

    companion object {
        val None = ModelDownloadCancellation { false }
    }
}

/** 领域端口。未来的显式界面操作可以调用它，但目前没有界面与之耦合。 */
interface ModelDownloadRepository {
    fun download(
        request: ModelDownloadRequest,
        cancellation: ModelDownloadCancellation = ModelDownloadCancellation.None,
    ): ModelDownloadResult
}
