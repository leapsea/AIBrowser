package com.leapsea.aibrowser.data.download.tasks

import com.leapsea.aibrowser.domain.download.tasks.DownloadTaskStatus

/** 纯状态策略用于在不依赖 Android/SQLite 的测试中固定代际与终态规则。 */
internal object DownloadTaskStatePolicy {
    // 只有这三个状态表示尚可能占用队列与 Worker；终态永远不能被旧运行认领。
    val active = setOf(
        DownloadTaskStatus.QUEUED,
        DownloadTaskStatus.RUNNING,
        DownloadTaskStatus.COPYING,
    )

    fun canClaim(status: DownloadTaskStatus, expectedGeneration: Long, actualGeneration: Long): Boolean =
        // 状态与代际必须同时相等，避免 retry 后旧 WorkRequest 抢占新任务。
        status == DownloadTaskStatus.QUEUED && expectedGeneration == actualGeneration

    fun canWorkerWrite(
        status: DownloadTaskStatus,
        expectedGeneration: Long,
        actualGeneration: Long,
        expectedRunToken: String,
        actualRunToken: String?,
    ): Boolean = status in setOf(DownloadTaskStatus.RUNNING, DownloadTaskStatus.COPYING) &&
        // runToken 区分同一 generation 下因系统重调度产生的不同 Worker 实例。
        expectedGeneration == actualGeneration && expectedRunToken == actualRunToken

    // 溢出必须显式失败，不能回绕后重新接受极旧 Worker。
    fun retryGeneration(current: Long): Long = Math.addExact(current, 1L)
}
