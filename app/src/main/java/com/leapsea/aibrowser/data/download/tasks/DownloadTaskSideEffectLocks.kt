package com.leapsea.aibrowser.data.download.tasks

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock

internal class DownloadTaskLockLease internal constructor(
    // Lease 同时携带 key 与 Entry，释放无需再次从可变 map 猜测当前锁实例。
    internal val taskId: String,
    internal val entry: DownloadTaskSideEffectLocks.Entry,
)

/**
 * 每个 taskId 的进程级互斥覆盖私有下载和 SAF 复制。新 generation 必须等待旧 Worker
 * 完全退出；Provider 的重试/终态删除也使用同一把锁，避免外部副作用与状态跳转竞态。
 * 引用在等待锁之前递增，因此持锁者释放时不能移除仍有等待者使用的 Entry。
 */
internal object DownloadTaskSideEffectLocks {
    internal class Entry(
        val lock: ReentrantLock = ReentrantLock(true),
        val references: AtomicInteger = AtomicInteger(0),
    )

    private val entries = ConcurrentHashMap<String, Entry>()

    /**
     * compute 原子取得 Entry 并增加引用；即使等待超时，也必须经 releaseReference 对称递减。
     * 这避免旧锁被移除后，第三个线程创建新锁并与旧持有者并发。
     */
    fun tryAcquire(taskId: String, timeoutSeconds: Long): DownloadTaskLockLease? {
        val entry = entries.compute(taskId) { _, current ->
            (current ?: Entry()).also { it.references.incrementAndGet() }
        }!!
        return if (entry.lock.tryLock(timeoutSeconds, TimeUnit.SECONDS)) {
            DownloadTaskLockLease(taskId, entry)
        } else {
            releaseReference(taskId, entry)
            null
        }
    }

    /**
     * 先解锁再在 compute 内递减引用；等待者已提前计数，所以引用为零时保证无人使用。
     * 条件移除与新 acquire 的 compute 串行，不会删除已被重新引用的 Entry。
     */
    fun release(lease: DownloadTaskLockLease) {
        lease.entry.lock.unlock()
        releaseReference(lease.taskId, lease.entry)
    }

    private fun releaseReference(taskId: String, expected: Entry) {
        // 身份比较防御理论上的旧 Lease，绝不能递减后来为同 taskId 创建的新 Entry。
        entries.computeIfPresent(taskId) { _, current ->
            if (current !== expected) return@computeIfPresent current
            val remaining = current.references.decrementAndGet()
            check(remaining >= 0) { "下载任务锁引用计数失衡" }
            current.takeIf { remaining > 0 }
        }
    }
}
