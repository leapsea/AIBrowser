package com.leapsea.aibrowser.domain.translation

/** 下载中模型行显示的进度说明。 */
enum class TranslationModelDownloadPhase {
    // 设置了仅 Wi-Fi 但当前不在不计流量网络：ML Kit 会一直等到连上 Wi-Fi 才开始。
    WAITING_FOR_WIFI,
    DOWNLOADING,
}

/**
 * 模型下载的展示与兜底策略。
 *
 * ML Kit 下载接口没有进度回调，模型约 30 MB，慢速网络下几分钟才能完成；固定的短超时会把仍在进行的下载
 * 误判为失败（底层下载并不会因此取消）。因此只保留很长的兜底超时，用于 SDK 任务确实不再回调的情况；
 * 正常的网络失败由 SDK 自己返回。
 */
object TranslationModelDownloadPolicy {
    /** 兜底超时：超过后恢复为可重试状态；若底层下载之后完成，状态仍会更新为已下载。 */
    const val STALLED_DOWNLOAD_TIMEOUT_MS = 30 * 60 * 1000L

    fun phase(wifiOnly: Boolean, onUnmeteredNetwork: Boolean): TranslationModelDownloadPhase =
        if (wifiOnly && !onUnmeteredNetwork) TranslationModelDownloadPhase.WAITING_FOR_WIFI
        else TranslationModelDownloadPhase.DOWNLOADING
}
