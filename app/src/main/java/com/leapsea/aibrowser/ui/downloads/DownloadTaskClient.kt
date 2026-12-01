package com.leapsea.aibrowser.ui.downloads

import com.leapsea.aibrowser.data.download.tasks.DownloadTaskUris
import android.content.ContentResolver
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.leapsea.aibrowser.domain.download.tasks.CreateDownloadTaskRequest
import com.leapsea.aibrowser.domain.download.tasks.DownloadHeaderExtrasCodec
import com.leapsea.aibrowser.domain.download.tasks.DownloadTaskContract
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class DownloadTaskRow(
    // Provider 只给 UI 展示与操作所需字段；完整 URL/目标 URI 永不进入该 DTO。
    val taskId: String,
    val status: String,
    val displayName: String,
    val mimeType: String?,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val partialPossible: Boolean,
    val bytesPerSecond: Long,
    val etaSeconds: Long,
    val segmentBytes: LongArray,
    val activeConnections: Int,
    val downloadMode: String?,
    val createdAt: Long,
    val updatedAt: Long,
    // 终态错误码只用于选择本地化原因文案，不携带异常原文或服务器地址。
    val failureCode: String? = null,
)

/** UI 只能借 Provider 合同观察任务，不能跨进程直接访问数据库或 WorkManager。 */
class DownloadTaskClient(context: Context) : AutoCloseable {
    private val resolver: ContentResolver = context.contentResolver
    // authority 由共享合同统一派生，避免 UI 硬编码 applicationId 或跨版本 URI。
    private val uri = DownloadTaskUris.tasks(context.packageName)
    // 单串行读取让连续 provider 通知按顺序投影，避免旧快照覆盖较新的列表。
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    // observer 与查询回调都经主线程交给 Activity，保持 View 生命周期规则一致。
    private val handler = Handler(Looper.getMainLooper())
    private var observer: ContentObserver? = null
    // observer 不缓存任务数据，Provider 仍是状态与授权判断的唯一来源。
    private val closed = AtomicBoolean(false)

    fun query(callback: (Result<List<DownloadTaskRow>>) -> Unit) {
        // ContentProvider 可能因数据库 I/O 短暂阻塞，列表查询不能占用主线程。
        if (closed.get()) return
        executor.execute {
            val rows = runCatching { checkNotNull(resolver.query(uri, DownloadTaskContract.QUERY_COLUMNS, null, null, null)).use { cursor ->
                // 按合同列名解析下标，Provider 调整列顺序或增加列时不会读错字段。
                fun column(name: String) = cursor.getColumnIndexOrThrow(name)
                val taskId = column(DownloadTaskContract.COLUMN_TASK_ID)
                val status = column(DownloadTaskContract.COLUMN_STATUS)
                val displayName = column(DownloadTaskContract.COLUMN_DISPLAY_NAME)
                val mimeType = column(DownloadTaskContract.COLUMN_MIME_TYPE)
                val bytesDownloaded = column(DownloadTaskContract.COLUMN_BYTES_DOWNLOADED)
                val totalBytes = column(DownloadTaskContract.COLUMN_TOTAL_BYTES)
                val createdAt = column(DownloadTaskContract.COLUMN_CREATED_AT)
                val updatedAt = column(DownloadTaskContract.COLUMN_UPDATED_AT)
                val partialPossible = column(DownloadTaskContract.COLUMN_PARTIAL_POSSIBLE)
                val bytesPerSecond = column(DownloadTaskContract.COLUMN_BYTES_PER_SECOND)
                val etaSeconds = column(DownloadTaskContract.COLUMN_ETA_SECONDS)
                val segmentBytes = column(DownloadTaskContract.COLUMN_SEGMENT_BYTES)
                val activeConnections = column(DownloadTaskContract.COLUMN_ACTIVE_CONNECTIONS)
                val downloadMode = column(DownloadTaskContract.COLUMN_DOWNLOAD_MODE)
                val failureCode = column(DownloadTaskContract.COLUMN_FAILURE_CODE)
                buildList {
                    while (cursor.moveToNext()) add(
                        DownloadTaskRow(
                            taskId = cursor.getString(taskId), status = cursor.getString(status),
                            displayName = cursor.getString(displayName), mimeType = cursor.getString(mimeType),
                            bytesDownloaded = cursor.getLong(bytesDownloaded), totalBytes = cursor.getLong(totalBytes),
                            partialPossible = cursor.getInt(partialPossible) != 0,
                            bytesPerSecond = cursor.getLong(bytesPerSecond),
                            etaSeconds = cursor.getLong(etaSeconds),
                            segmentBytes = cursor.getString(segmentBytes).orEmpty().split(',')
                                .mapNotNull(String::toLongOrNull).toLongArray(),
                            activeConnections = cursor.getInt(activeConnections),
                            downloadMode = cursor.getString(downloadMode),
                            createdAt = cursor.getLong(createdAt),
                            updatedAt = cursor.getLong(updatedAt),
                            failureCode = cursor.getString(failureCode),
                        ),
                    )
                }
            } }
            // 查询失败与空列表分开传递；关闭后不再交付捕获了 Activity 的回调。
            if (!closed.get()) handler.post { if (!closed.get()) callback(rows) }
        }
    }

    /**
     * 创建下载任务的公共入口：请求头（含 Cookie、Referer）随本次请求一次性交给 Provider，
     * 作为该任务独有的参数入库，不在客户端或其他任务间缓存复用。
     */
    fun create(request: CreateDownloadTaskRequest, callback: (Bundle) -> Unit) {
        val headers = DownloadHeaderExtrasCodec.encode(request.requestHeaders)
        callAsync(DownloadTaskContract.METHOD_CREATE, Bundle().apply {
            putString(DownloadTaskContract.EXTRA_URL, request.url)
            putString(DownloadTaskContract.EXTRA_DESTINATION_URI, request.destinationUri)
            putInt(DownloadTaskContract.EXTRA_RESULT_FLAGS, request.grantFlags)
            putString(DownloadTaskContract.EXTRA_DISPLAY_NAME, request.displayName)
            putString(DownloadTaskContract.EXTRA_MIME_TYPE, request.mimeType)
            putString(DownloadTaskContract.EXTRA_DESTINATION_MODE, request.destinationMode.name)
            putInt(DownloadTaskContract.EXTRA_PARALLEL_CONNECTIONS, request.parallelConnections)
            putBoolean(DownloadTaskContract.EXTRA_WIFI_ONLY, request.wifiOnly)
            putBoolean(DownloadTaskContract.EXTRA_ALLOW_EXISTING_TASK, request.allowExistingTask)
            putBoolean(DownloadTaskContract.EXTRA_FILE_CONFLICT_CONFIRMED, request.fileConflictConfirmed)
            putBoolean(DownloadTaskContract.EXTRA_OVERWRITE_EXISTING, request.overwriteExisting)
            putString(DownloadTaskContract.EXTRA_COOKIE, headers.cookie)
            putStringArrayList(DownloadTaskContract.EXTRA_REQUEST_HEADER_NAMES, ArrayList(headers.names))
            putStringArrayList(DownloadTaskContract.EXTRA_REQUEST_HEADER_VALUES, ArrayList(headers.values))
        }, callback)
    }

    fun callAsync(method: String, extras: Bundle, callback: (Bundle) -> Unit) {
        // Provider call 可能触发 SQLite 或调度 I/O，绝不能在点击回调的主线程执行。
        if (closed.get()) return
        executor.execute {
            val result = runCatching { resolver.call(uri, method, null, extras) ?: Bundle() }
                .getOrElse { Bundle().apply { putBoolean(DownloadTaskContract.RESULT_OK, false) } }
            if (!closed.get()) handler.post { if (!closed.get()) callback(result) }
        }
    }

    fun observe(onChanged: () -> Unit) {
        // 监听 Provider 通知，而不是固定轮询，前台外会由 Activity 主动注销。
        if (closed.get() || observer != null) return
        observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) = onChanged()
        }.also { resolver.registerContentObserver(uri, true, it) }
    }

    fun stopObserving() {
        // 重复调用安全，避免生命周期交错时遗漏注销导致 Activity 泄漏。
        observer?.let(resolver::unregisterContentObserver)
        observer = null
    }

    override fun close() {
        // 先封闭回调闸门，已经进入主线程队列的任务也无法触碰已销毁页面。
        if (!closed.compareAndSet(false, true)) return
        stopObserving()
        executor.shutdownNow()
    }
}
