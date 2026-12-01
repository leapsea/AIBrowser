package com.leapsea.aibrowser.domain.download.tasks

import java.util.Locale

/**
 * 创建下载任务的公共参数。调用方（下载页、网页链接、网络日志等）只构造此对象，
 * 由 [com.leapsea.aibrowser.ui.downloads.DownloadTaskClient.create] 统一编码为跨进程 Bundle，
 * 不再各自拼装 Cookie 与 Header 并行数组。
 *
 * [requestHeaders] 是只属于本任务的请求头快照（可含 Cookie、Referer、User-Agent 等），
 * Provider 校验后写入该任务自己的记录；下载引擎不使用 Cookie Jar，其他任务（包括同站任务）
 * 既不会读到也不会改写这份参数。
 */
data class CreateDownloadTaskRequest(
    val url: String,
    val destinationUri: String,
    val destinationMode: DownloadDestinationMode,
    val displayName: String,
    val mimeType: String,
    val parallelConnections: Int,
    val wifiOnly: Boolean,
    /** 授予 Provider 的 URI 权限标志，Provider 据此持久化目录授权。 */
    val grantFlags: Int,
    val allowExistingTask: Boolean = false,
    val fileConflictConfirmed: Boolean = false,
    val overwriteExisting: Boolean = false,
    val requestHeaders: Map<String, String> = emptyMap(),
)

/** 跨进程 ABI 中 Header 的编码形态：Cookie 单独一个参数，其余为等长的名称与值数组。 */
data class DownloadHeaderExtras(
    val cookie: String?,
    val names: List<String>,
    val values: List<String>,
)

object DownloadHeaderExtrasCodec {
    /** 拆分 Cookie 与其余 Header；名称比较不区分大小写，保留调用方给出的顺序与写法。 */
    fun encode(headers: Map<String, String>): DownloadHeaderExtras {
        val cookie = headers.entries.firstOrNull { it.key.lowercase(Locale.ROOT) == COOKIE }?.value
        val rest = headers.entries.filter { it.key.lowercase(Locale.ROOT) != COOKIE }
        return DownloadHeaderExtras(cookie, rest.map { it.key }, rest.map { it.value })
    }

    private const val COOKIE = "cookie"
}
