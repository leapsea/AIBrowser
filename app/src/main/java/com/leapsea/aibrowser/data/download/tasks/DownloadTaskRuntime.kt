package com.leapsea.aibrowser.data.download.tasks

import android.content.Context
import java.util.concurrent.ConcurrentHashMap

/**
 * 默认进程内的下载对象图。Provider 和 Worker 共用一个 SQLiteOpenHelper；:web 进程不引用
 * 此对象，只通过非导出 Provider 访问。v1 基线不包含旧版 Keystore 解码路径。
 */
internal object DownloadTaskRuntime {
    @Volatile
    private var repositoryInstance: SQLiteDownloadTaskRepository? = null
    private val activeEngines = ConcurrentHashMap<String, PersistentDownloadEngine>()

    /** Provider 与 Worker 同进程，取消命令可直接中断仍阻塞在网络 I/O 的当前任务。 */
    fun registerActive(taskId: String, engine: PersistentDownloadEngine) {
        activeEngines[taskId] = engine
    }

    fun cancelActive(taskId: String) {
        activeEngines[taskId]?.cancel()
    }

    fun unregisterActive(taskId: String, engine: PersistentDownloadEngine) {
        activeEngines.remove(taskId, engine)
    }

    fun repository(context: Context): SQLiteDownloadTaskRepository = repositoryInstance ?: synchronized(this) {
        // 双重检查保证 Provider 与多个 Worker 线程只共享一个可关闭语义明确的 Helper。
        repositoryInstance ?: SQLiteDownloadTaskRepository(
            DownloadTaskDatabase(context.applicationContext),
        ).also {
            // 必须先恢复再发布；并发 Worker 会等在同一对象锁，不会误回收本进程运行。
            it.recoverInterruptedRuns()
            repositoryInstance = it
        }
    }
}
