package com.leapsea.aibrowser.data.download.tasks

import android.content.Context
import com.leapsea.aibrowser.domain.download.DownloadConcurrencyPolicy
import java.io.Closeable
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException

/** 进程退出时由系统自动释放的文件锁，限制真正进入网络传输的任务数量。 */
internal class DownloadConcurrencyGate(context: Context) {
    private val directory = context.filesDir.resolve("download-concurrency-slots").apply { mkdirs() }

    fun tryAcquire(maxConcurrentDownloads: Int): Lease? {
        val count = maxConcurrentDownloads.coerceIn(
            DownloadConcurrencyPolicy.MIN_DOWNLOADS,
            DownloadConcurrencyPolicy.MAX_DOWNLOADS,
        )
        repeat(count) { index ->
            val file = RandomAccessFile(directory.resolve("slot-$index.lock"), "rw")
            val lock = try {
                file.channel.tryLock()
            } catch (_: OverlappingFileLockException) {
                null
            } catch (error: Throwable) {
                file.close()
                throw error
            }
            if (lock != null) return Lease(file, lock)
            file.channel.close()
            file.close()
        }
        return null
    }

    class Lease internal constructor(private val file: RandomAccessFile, private val lock: FileLock) : Closeable {
        override fun close() {
            runCatching { lock.release() }
            runCatching { lock.channel().close() }
            runCatching { file.close() }
        }
    }
}
