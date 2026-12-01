package com.leapsea.aibrowser.domain.resourcesniff

import com.leapsea.aibrowser.domain.networkrequests.NetworkResourceType
import java.net.URI
import java.util.Locale

/**
 * 内置的可嗅探格式分类。扩展名集合是唯一事实源，筛选、分类与列表徽标都从这里读取。
 * HLS 播放列表与分片（m3u8/ts）不在任何分类中：单独下载拿不到完整媒体文件。
 */
enum class SniffFormatCategory(val extensions: Set<String>) {
    AUDIO(setOf("aac", "amr", "flac", "m4a", "mid", "midi", "mp3", "oga", "ogg", "opus", "wav", "weba", "wma")),
    VIDEO(setOf("3gp", "avi", "flv", "m4v", "mkv", "mov", "mp4", "mpeg", "mpg", "ogv", "rmvb", "webm", "wmv")),
    DOCUMENT(
        setOf(
            "csv", "doc", "docx", "epub", "md", "odp", "ods", "odt", "pages", "ppt", "pptx", "rtf",
            "txt", "wps", "xls", "xlsx",
        ),
    ),
    PDF(setOf("pdf")),
}

/** 嗅探列表中的一条资源；ID 只在当前进程、当前 Tab 内有效。 */
data class SniffedResource(
    val id: Long,
    val url: String,
    val category: SniffFormatCategory,
    /** 用于列表徽标；无扩展名的音视频流为 null。 */
    val extension: String?,
    val capturedAtEpochMs: Long,
)

/** 用户勾选的格式；空集合表示什么都不显示，而不是“全部”。 */
data class ResourceSniffFilter(
    val categories: Set<SniffFormatCategory> = SniffFormatCategory.entries.toSet(),
) {
    fun matches(resource: SniffedResource): Boolean = resource.category in categories
}

/**
 * 判断一次 WebView 请求是否属于可下载资源。
 * 只接受 GET 且未被拦截的请求；扩展名优先，其次才用 Sec-Fetch-Dest 推出的音视频类型兜底，
 * 以覆盖 `/stream?id=1` 这类无扩展名的媒体地址。
 */
object ResourceSniffClassifier {
    private val excludedExtensions = setOf("m3u8", "ts")

    fun classify(
        url: String,
        method: String,
        blocked: Boolean,
        resourceType: NetworkResourceType?,
    ): SniffFormatCategory? {
        if (blocked || !method.equals("GET", ignoreCase = true)) return null
        val extension = extensionOf(url)
        if (extension != null) {
            if (extension in excludedExtensions) return null
            SniffFormatCategory.entries.firstOrNull { extension in it.extensions }?.let { return it }
        }
        return when (resourceType) {
            NetworkResourceType.AUDIO -> SniffFormatCategory.AUDIO
            NetworkResourceType.VIDEO -> SniffFormatCategory.VIDEO
            else -> null
        }
    }

    /** 只取 path 最后一段的扩展名；query 中的 `.mp4` 不参与判断，避免误认跳转参数。 */
    fun extensionOf(url: String): String? = runCatching { URI(url).path }.getOrNull().orEmpty()
        .substringAfterLast('/', "")
        .substringAfterLast('.', "")
        .lowercase(Locale.ROOT)
        .takeIf { it.length in 1..MAX_EXTENSION_LENGTH && it.all(Char::isLetterOrDigit) }

    private const val MAX_EXTENSION_LENGTH = 5
}

/**
 * 按 Tab 隔离的嗅探状态与资源列表。开关只存在于内存：默认关闭，Tab 关闭或进程重启后失效。
 * [record] 在 WebView 网络线程调用，实现必须线程安全且在开关关闭时零成本返回。
 */
interface ResourceSniffRepository {
    fun isEnabled(tabId: String): Boolean
    fun setEnabled(tabId: String, enabled: Boolean)

    /** 仅在该 Tab 已开启嗅探时记录；同一 URL 只保留首次记录（视频 Range 请求会重复出现）。 */
    fun record(
        tabId: String,
        url: String,
        category: SniffFormatCategory,
        requestHeaders: Map<String, String> = emptyMap(),
    )

    fun list(tabId: String): List<SniffedResource>

    /** 用户点击下载时才组合请求头与 Cookie，列表快照中不出现任何 Header。 */
    fun requestHeadersForDownload(tabId: String, resourceId: Long): Map<String, String>

    fun clear(tabId: String)

    /** Tab 关闭：撤销开关、记录与 Cookie 来源。 */
    fun releaseTab(tabId: String)
}

/** 格式筛选是全局偏好，所有 Tab 共用；读取失败时回退为全部格式。 */
interface ResourceSniffFilterRepository {
    fun load(): ResourceSniffFilter
    fun save(filter: ResourceSniffFilter)
}
