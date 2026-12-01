package com.leapsea.aibrowser.data.download.tasks

import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap

internal data class PersistentTransferProgress(
    val downloaded: Long,
    val total: Long?,
    val segmentBytes: LongArray,
    val activeConnections: Int,
    val mode: String,
)

internal data class DownloadRuntimeProgressSnapshot(
    val bytesPerSecond: Long,
    val etaSeconds: Long,
    val segmentBytes: LongArray,
    val activeConnections: Int,
    val mode: String,
)

/** 仅保存当前进程的瞬态速度/分片投影；任务身份之外的数据不会写入数据库。 */
internal object DownloadRuntimeProgress {
    private data class Started(val at: Long, val firstBytes: Long)
    private val started = ConcurrentHashMap<String, Started>()
    private val snapshots = ConcurrentHashMap<String, DownloadRuntimeProgressSnapshot>()

    fun publish(taskId: String, progress: PersistentTransferProgress) {
        val now = SystemClock.elapsedRealtime()
        val origin = started.getOrPut(taskId) { Started(now, progress.downloaded) }
        val elapsed = (now - origin.at).coerceAtLeast(1L)
        val transferred = (progress.downloaded - origin.firstBytes).coerceAtLeast(0L)
        val speed = transferred * 1_000L / elapsed
        val eta = if (progress.total != null && progress.total > progress.downloaded && speed > 0L) {
            (progress.total - progress.downloaded + speed - 1L) / speed
        } else {
            -1L
        }
        snapshots[taskId] = DownloadRuntimeProgressSnapshot(
            bytesPerSecond = speed,
            etaSeconds = eta,
            segmentBytes = progress.segmentBytes.copyOf(),
            activeConnections = progress.activeConnections,
            mode = progress.mode,
        )
    }

    fun snapshot(taskId: String): DownloadRuntimeProgressSnapshot? = snapshots[taskId]

    fun clear(taskId: String) {
        started.remove(taskId)
        snapshots.remove(taskId)
    }
}
