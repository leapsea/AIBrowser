package com.leapsea.aibrowser.domain.download.tasks


/**
 * 下载管理跨进程合同。合同只暴露任务标识和展示字段，不允许完整下载 URL 或 SAF URI
 * 进入 Cursor、WorkManager Data、日志与界面进程的长期状态。
 */
object DownloadTaskContract {
    // Authority 只在运行时拼接 applicationId，避免 debug/release 变体发生硬编码冲突。
    const val AUTHORITY_SUFFIX = ".download-tasks"
    const val PATH_TASKS = "tasks"

    const val METHOD_CREATE = "create"
    const val METHOD_CANCEL = "cancel"
    const val METHOD_RETRY = "retry"
    const val METHOD_REDOWNLOAD = "redownload"
    const val METHOD_RESOLVE_OUTPUT = "resolve_output"
    const val METHOD_DELETE_RECORD = "delete_record"
    const val METHOD_DELETE_FILE_AND_RECORD = "delete_file_and_record"

    // 命令名稳定后，UI 与 Provider 可以独立演进而不共享数据库或 WorkManager 类型。

    // create 的 URL 与目标 URI 经同步 Binder 交给 Provider 校验并写入独立任务。
    const val EXTRA_URL = "url"
    const val EXTRA_DESTINATION_URI = "destination_uri"
    const val EXTRA_RESULT_FLAGS = "result_flags"
    const val EXTRA_DISPLAY_NAME = "display_name"
    const val EXTRA_MIME_TYPE = "mime_type"
    const val EXTRA_TASK_ID = "task_id"
    const val EXTRA_DESTINATION_MODE = "destination_mode"
    const val EXTRA_PARALLEL_CONNECTIONS = "parallel_connections"
    const val EXTRA_WIFI_ONLY = "wifi_only"
    const val EXTRA_OVERWRITE_EXISTING = "overwrite_existing"
    const val EXTRA_ALLOW_EXISTING_TASK = "allow_existing_task"
    const val EXTRA_FILE_CONFLICT_CONFIRMED = "file_conflict_confirmed"
    /** Cookie 与通用 Header 是每个 create 命令的独立快照，Provider 不会与 Tab 共享。 */
    const val EXTRA_COOKIE = "cookie"
    const val EXTRA_REQUEST_HEADER_NAMES = "request_header_names"
    const val EXTRA_REQUEST_HEADER_VALUES = "request_header_values"

    // 失败结果只给稳定错误码与用户安全消息，绝不透传异常、URL 或目标 URI。

    const val RESULT_OK = "ok"
    const val RESULT_TASK_ID = "task_id"
    const val RESULT_GENERATION = "generation"
    // 仅 resolve_output 在用户点击后瞬态返回；调用方不得缓存或写入日志。
    const val RESULT_DESTINATION_URI = "destination_uri"
    const val RESULT_DIRECTORY_URI = "directory_uri"
    const val RESULT_DISPLAY_PATH = "display_path"
    const val RESULT_MIME_TYPE = "mime_type"
    const val RESULT_ERROR_CODE = "error_code"
    const val RESULT_ERROR_MESSAGE = "error_message"
    const val RESULT_EXISTING_TASK_STATUS = "existing_task_status"
    const val RESULT_EXISTING_FILE = "existing_file"

    const val COLUMN_TASK_ID = "task_id"
    const val COLUMN_STATUS = "status"
    const val COLUMN_DISPLAY_NAME = "display_name"
    const val COLUMN_MIME_TYPE = "mime_type"
    const val COLUMN_BYTES_DOWNLOADED = "bytes_downloaded"
    const val COLUMN_TOTAL_BYTES = "total_bytes"
    const val COLUMN_CREATED_AT = "created_at"
    const val COLUMN_UPDATED_AT = "updated_at"
    const val COLUMN_FAILURE_CODE = "failure_code"
    const val COLUMN_PARTIAL_POSSIBLE = "partial_possible"
    const val COLUMN_GENERATION = "generation"
    const val COLUMN_BYTES_PER_SECOND = "bytes_per_second"
    const val COLUMN_ETA_SECONDS = "eta_seconds"
    const val COLUMN_SEGMENT_BYTES = "segment_bytes"
    const val COLUMN_ACTIVE_CONNECTIONS = "active_connections"
    const val COLUMN_DOWNLOAD_MODE = "download_mode"

    // Cursor 列顺序是跨进程 ABI；新增列只能追加，不能静默重排既有列。

    val QUERY_COLUMNS = arrayOf(
        COLUMN_TASK_ID,
        COLUMN_STATUS,
        COLUMN_DISPLAY_NAME,
        COLUMN_MIME_TYPE,
        COLUMN_BYTES_DOWNLOADED,
        COLUMN_TOTAL_BYTES,
        COLUMN_CREATED_AT,
        COLUMN_UPDATED_AT,
        COLUMN_FAILURE_CODE,
        COLUMN_PARTIAL_POSSIBLE,
        COLUMN_GENERATION,
        COLUMN_BYTES_PER_SECOND,
        COLUMN_ETA_SECONDS,
        COLUMN_SEGMENT_BYTES,
        COLUMN_ACTIVE_CONNECTIONS,
        COLUMN_DOWNLOAD_MODE,
    )

    /** authority 由包名派生；Android Uri 的构造放在数据层 DownloadTaskUris，domain 不依赖平台类型。 */
    fun authority(packageName: String): String = packageName + AUTHORITY_SUFFIX
}

/** 状态值按持久化字符串传递，新增状态时旧界面仍可安全显示未知值。 */
enum class DownloadTaskStatus {
    // QUEUED 可被同 generation Worker 认领；RUNNING 表示只写私有 part。
    QUEUED,
    RUNNING,
    COPYING,
    // COPY 到 SAF 期间失败必须保留 partialPossible，不能把 FAILED 当作无落盘副作用。
    COMPLETED,
    FAILED,
    CANCELLED,
}

/** 错误码不包含服务端地址、目标 URI 或异常原文，避免跨进程与日志泄漏。 */
object DownloadFailureCode {
    // 错误码面向可恢复动作分类，避免界面依赖底层网络或厂商 Provider 异常文本。
    const val INVALID_REQUEST = "INVALID_REQUEST"
    const val CONFLICT = "CONFLICT"
    const val QUEUE_FULL = "QUEUE_FULL"
    const val DESTINATION_PERMISSION = "DESTINATION_PERMISSION"
    const val NETWORK_POLICY = "NETWORK_POLICY"
    const val NETWORK = "NETWORK"
    const val HTTP = "HTTP"
    const val HTTP_SERVER = "HTTP_SERVER"
    const val SIZE_LIMIT = "SIZE_LIMIT"
    const val CONTENT_CHANGED = "CONTENT_CHANGED"
    // DESTINATION_WRITE 与网络失败分离，便于用户重新选择保存位置而不是盲目重试。
    const val DESTINATION_WRITE = "DESTINATION_WRITE"
    const val INTERNAL = "INTERNAL"
}
