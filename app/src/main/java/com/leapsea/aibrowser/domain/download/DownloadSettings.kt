package com.leapsea.aibrowser.domain.download

/**
 * 下载管理页的全局默认值。任务创建时会把传输参数复制进独立任务，因此后续修改只影响
 * 新任务；目录 URI 只存于应用私有偏好和任务库，不进入列表摘要。
 */
data class DownloadSettings(
    val parallelConnections: Int = DownloadThreadPolicy.DEFAULT_CONNECTIONS,
    val maxConcurrentDownloads: Int = DownloadConcurrencyPolicy.DEFAULT_DOWNLOADS,
    val wifiOnly: Boolean = false,
    val overwriteExisting: Boolean = false,
    val destinationTreeUri: String? = null,
    val activeSortOrder: DownloadActiveSortOrder = DownloadActiveSortOrder.RUNNING_FIRST,
)

enum class DownloadActiveSortOrder { RUNNING_FIRST, QUEUED_FIRST }

interface DownloadSettingsRepository {
    fun load(): DownloadSettings
    fun save(settings: DownloadSettings)
}

object DownloadThreadPolicy {
    const val MIN_CONNECTIONS = 1
    const val MAX_CONNECTIONS = 8
    const val DEFAULT_CONNECTIONS = 2

    fun requireValid(value: Int): Int {
        require(value in MIN_CONNECTIONS..MAX_CONNECTIONS) { "下载连接数必须在 1 到 8 之间" }
        return value
    }
}

object DownloadConcurrencyPolicy {
    const val MIN_DOWNLOADS = 1
    const val MAX_DOWNLOADS = 4
    const val DEFAULT_DOWNLOADS = 2

    fun requireValid(value: Int): Int {
        require(value in MIN_DOWNLOADS..MAX_DOWNLOADS) { "同时下载数必须在 1 到 4 之间" }
        return value
    }
}
