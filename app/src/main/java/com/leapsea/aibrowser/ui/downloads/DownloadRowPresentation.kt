package com.leapsea.aibrowser.ui.downloads

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.leapsea.aibrowser.R
import java.util.Locale

/**
 * 下载行的文件类别，只决定图标与无障碍类别名，不参与打开方式或安全判断。
 * 打开文件仍以 Provider 返回的 MIME 与 APK 授权流程为准。
 */
enum class DownloadFileType(@DrawableRes val icon: Int, @StringRes val label: Int) {
    APK(R.drawable.ic_file_apk, R.string.download_file_type_apk),
    IMAGE(R.drawable.ic_file_image, R.string.download_file_type_image),
    VIDEO(R.drawable.ic_file_video, R.string.download_file_type_video),
    AUDIO(R.drawable.ic_file_audio, R.string.download_file_type_audio),
    ARCHIVE(R.drawable.ic_file_archive, R.string.download_file_type_archive),
    DOCUMENT(R.drawable.ic_file_document, R.string.download_file_type_document),
    OTHER(R.drawable.ic_file_generic, R.string.download_file_type_other);

    companion object {
        private val ARCHIVE_EXTENSIONS = setOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "zst")
        private val DOCUMENT_EXTENSIONS = setOf(
            "pdf", "txt", "md", "doc", "docx", "xls", "xlsx", "csv", "ppt", "pptx", "epub", "rtf", "odt", "json",
        )
        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "svg", "avif")
        private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "webm", "mov", "avi", "flv", "m4v", "3gp", "ts")
        private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "wma")

        /**
         * 扩展名优先于 MIME：服务端常把任意附件声明成 octet-stream，文件名更贴近用户预期。
         * 两者都无法识别时归入通用文件，不做内容嗅探。
         */
        fun classify(displayName: String, mimeType: String?): DownloadFileType {
            val extension = displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
            val mime = mimeType.orEmpty().lowercase(Locale.ROOT)
            return when {
                extension == "apk" || mime == "application/vnd.android.package-archive" -> APK
                extension in IMAGE_EXTENSIONS -> IMAGE
                extension in VIDEO_EXTENSIONS -> VIDEO
                extension in AUDIO_EXTENSIONS -> AUDIO
                extension in ARCHIVE_EXTENSIONS -> ARCHIVE
                extension in DOCUMENT_EXTENSIONS -> DOCUMENT
                mime.startsWith("image/") -> IMAGE
                mime.startsWith("video/") -> VIDEO
                mime.startsWith("audio/") -> AUDIO
                mime.contains("zip") || mime.contains("compressed") || mime.contains("x-tar") -> ARCHIVE
                mime.startsWith("text/") || mime == "application/pdf" -> DOCUMENT
                else -> OTHER
            }
        }
    }
}

/** 字节与百分比的纯格式化，列表、摘要和通知共用同一单位换算。 */
object DownloadDisplayFormatter {
    private const val UNIT = 1024.0

    /** 只改变展示单位，排序、进度和完整性判断仍使用原始 Long 值。 */
    fun formatBytes(value: Long, locale: Locale = Locale.getDefault()): String {
        val bytes = value.coerceAtLeast(0L)
        return when {
            bytes < UNIT -> "$bytes B"
            bytes < UNIT * UNIT -> String.format(locale, "%.1f KB", bytes / UNIT)
            bytes < UNIT * UNIT * UNIT -> String.format(locale, "%.1f MB", bytes / (UNIT * UNIT))
            else -> String.format(locale, "%.1f GB", bytes / (UNIT * UNIT * UNIT))
        }
    }

    /** 总大小未知时返回 null，界面据此隐藏百分比而不是显示误导性的 0%。 */
    fun percent(downloaded: Long, total: Long): Int? {
        if (total <= 0L) return null
        return (downloaded.coerceIn(0L, total) * 100L / total).toInt()
    }
}

/**
 * 比较两次 Provider 快照，找出本页面可见期间刚结束的任务。
 * 首个快照没有基线，不能把历史完成记录当作新事件重复提示。
 */
object DownloadTransitionPolicy {
    private val FINISHED_STATUSES = setOf("COMPLETED", "FAILED")

    fun finishedSince(previous: List<DownloadTaskRow>?, current: List<DownloadTaskRow>): List<DownloadTaskRow> {
        if (previous == null) return emptyList()
        val previousStatus = previous.associate { it.taskId to it.status }
        return current.filter { row ->
            row.status in FINISHED_STATUSES && previousStatus[row.taskId] in ACTIVE_DOWNLOAD_STATUSES
        }
    }
}

/**
 * 行内状态标签只在补充信息时显示：当前标签页已说明的状态（“已完成”页的已完成、
 * “下载中”页的下载中、“失败”页的失败）不再在每一行重复；等待中、正在保存、已取消仍显示。
 */
object DownloadStatusLabelPolicy {
    fun showsStatus(status: String, filter: DownloadFilter): Boolean = when (filter) {
        DownloadFilter.ACTIVE -> status != "RUNNING"
        DownloadFilter.COMPLETED -> status != "COMPLETED"
        DownloadFilter.FAILED -> status != "FAILED"
    }
}
