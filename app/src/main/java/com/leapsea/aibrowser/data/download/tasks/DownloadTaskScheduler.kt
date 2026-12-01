package com.leapsea.aibrowser.data.download.tasks

import android.content.Context
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager

internal data class PreparedDownloadWork(val taskId: String, val request: OneTimeWorkRequest) {
    // workId 取自 WorkRequest 自身，Provider 不能用调用方传入 UUID 冒充绑定。
    val workId: String get() = request.id.toString()
}

/** WorkManager Data 只包含随机 taskId；位置、授权头和 generation 始终留在任务库。 */
internal class DownloadTaskScheduler(context: Context) {
    private val workManager = WorkManager.getInstance(context.applicationContext)

    fun prepare(taskId: String, wifiOnly: Boolean): PreparedDownloadWork {
        // CONNECTED 仅表达系统调度约束；Worker 仍会对最终 DNS 地址执行公网校验。
        val request = OneTimeWorkRequestBuilder<PersistentDownloadWorker>()
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(
                    if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED,
                ).build(),
            )
            .setInputData(
                // Data 不得新增 URL、URI、文件名等用户输入；数据库是唯一任务载荷来源。
                Data.Builder()
                    .putString(PersistentDownloadWorker.INPUT_TASK_ID, taskId)
                    .build(),
            )
            .addTag(TAG_DOWNLOAD)
            .build()
        // Provider 会先把 request.id CAS 绑定到任务，再真正 enqueue，消除先运行后绑定竞态。
        return PreparedDownloadWork(taskId, request)
    }

    fun enqueue(prepared: PreparedDownloadWork) {
        // Operation 异步失败也必须在释放 task lease 前可见，不能把“提交调用返回”当作已入队。
        workManager.enqueueUniqueWork(uniqueName(prepared.taskId), ExistingWorkPolicy.REPLACE, prepared.request)
            .result.get(2, java.util.concurrent.TimeUnit.SECONDS)
    }

    fun cancel(taskId: String) {
        // unique work 以随机 taskId 命名，不会让 WorkManager 数据库泄漏下载地址。
        workManager.cancelUniqueWork(uniqueName(taskId))
    }

    /**
     * 一次读取本功能全部 WorkInfo，再与最多 100 个 QUEUED UUID 比较。
     * 超时返回空集合并跳过绑定项修复，不能让一次 Provider 查询累计阻塞 200 秒。
     */
    fun missingOrFinished(workIds: Set<String>): Set<String> {
        if (workIds.isEmpty()) return emptySet()
        return try {
            val infos = workManager.getWorkInfosByTag(TAG_DOWNLOAD).get(2, java.util.concurrent.TimeUnit.SECONDS)
            val states = infos.associate { it.id.toString() to it.state }
            workIds.filterTo(mutableSetOf()) { workId ->
                val state = states[workId]
                state == null || state.isFinished
            }
        } catch (_: Exception) {
            // 查询超时不应误判为孤儿并替换可能仍运行的任务。
            emptySet()
        }
    }

    private fun uniqueName(taskId: String): String = "persistent-download-$taskId"

    // tag 只用于本功能运维筛选，不能包含 displayName、host 或状态说明。

    private companion object {
        const val TAG_DOWNLOAD = "persistent-download"
    }
}
