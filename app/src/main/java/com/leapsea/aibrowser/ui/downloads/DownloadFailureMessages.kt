package com.leapsea.aibrowser.ui.downloads

import androidx.annotation.StringRes
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.domain.download.tasks.DownloadFailureCode

/**
 * 把下载 Provider 返回的受控错误码映射为当前界面语言的文案。
 *
 * Provider 的 RESULT_ERROR_MESSAGE 是面向日志的中文描述，不随应用语言切换，
 * 因此界面只依据错误码选择字符串资源；未知错误码回退到调用方给出的通用文案。
 */
object DownloadFailureMessages {
    @StringRes
    fun messageFor(code: String?, @StringRes fallback: Int): Int = when (code) {
        DownloadFailureCode.INVALID_REQUEST -> R.string.download_error_invalid_request
        DownloadFailureCode.QUEUE_FULL -> R.string.download_error_queue_full
        DownloadFailureCode.DESTINATION_PERMISSION -> R.string.download_destination_permission_failed
        DownloadFailureCode.NETWORK_POLICY -> R.string.download_error_network_policy
        DownloadFailureCode.DESTINATION_WRITE -> R.string.download_error_destination_write
        else -> fallback
    }

    /**
     * 失败行的原因说明：覆盖 Worker 写入的终态错误码，让用户判断该重试、换目录还是放弃。
     * 未知或缺失错误码返回 null，由界面只显示通用“失败”状态。
     */
    @StringRes
    fun reasonFor(code: String?): Int? = when (code) {
        DownloadFailureCode.NETWORK -> R.string.download_reason_network
        DownloadFailureCode.HTTP -> R.string.download_reason_http
        DownloadFailureCode.HTTP_SERVER -> R.string.download_reason_http_server
        DownloadFailureCode.SIZE_LIMIT -> R.string.download_reason_size_limit
        DownloadFailureCode.CONTENT_CHANGED -> R.string.download_reason_content_changed
        DownloadFailureCode.INTERNAL -> R.string.download_reason_internal
        null, "" -> null
        else -> messageFor(code, R.string.download_reason_internal)
    }
}
