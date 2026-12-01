package com.leapsea.aibrowser.domain.download.tasks

/** UI 可见的下载任务摘要；URL、授权头与目标 URI 不属于这个跨进程模型。 */
data class DownloadTaskSummary(
    // taskId 是唯一可跨进程关联 Worker 的随机标识，不承担任何业务可读语义。
    val taskId: String,
    val status: DownloadTaskStatus,
    val displayName: String,
    val mimeType: String?,
    val bytesDownloaded: Long,
    val totalBytes: Long?,
    // totalBytes 为 null 表示服务端没有可信长度，界面应展示不确定进度而非伪百分比。
    val createdAt: Long,
    val updatedAt: Long,
    val failureCode: String?,
    val partialPossible: Boolean,
    // generation 只用于过滤旧事件，界面不得自行构造或递增。
    val generation: Long,
)

/** 经 Provider 完成权限与输入校验后才可进入仓储的创建命令。 */
data class CreateDownloadTask(
    // canonicalUrl 已去 fragment，仓储按普通浏览器任务数据直接保存。
    val canonicalUrl: String,
    val destinationUri: String,
    // displayName 与 mimeType 用于列表展示；URL 与目标仅由 Provider/Worker 读取。
    val displayName: String,
    val mimeType: String?,
    val destinationMode: DownloadDestinationMode = DownloadDestinationMode.DOCUMENT,
    val parallelConnections: Int = 2,
    val wifiOnly: Boolean = false,
    val overwriteExisting: Boolean = false,
    /** 创建时的独立快照；不从 Tab 或其他任务继承后续变更。 */
    val requestHeaders: Map<String, String> = emptyMap(),
)

enum class DownloadDestinationMode { DOCUMENT, TREE }

data class DownloadDestinationPayload(
    val mode: DownloadDestinationMode,
    /** 单文档模式下与 outputUri 相同；目录模式下是持久授权的 tree URI。 */
    val grantUri: String,
    /** 目录任务完成后才存在，供打开与精确删除使用。 */
    val outputUri: String?,
)

/** 仅 Worker 可读取的任务载荷，调用方不得记录或跨进程返回该对象。 */
data class DownloadTaskPayload(
    // 该载荷只活在 Worker 当前调用栈，禁止写入 Data、Intent、日志或缓存。
    val taskId: String,
    val generation: Long,
    // URL 只来自当前 taskId 对应数据库行，不能从 WorkManager Data 覆盖。
    val canonicalUrl: String,
    val destination: DownloadDestinationPayload,
    val displayName: String,
    val mimeType: String?,
    val parallelConnections: Int,
    val wifiOnly: Boolean,
    val overwriteExisting: Boolean,
    /** Worker 只使用当前 taskId 读出的头，禁止写回全局下载配置。 */
    val requestHeaders: Map<String, String>,
)
