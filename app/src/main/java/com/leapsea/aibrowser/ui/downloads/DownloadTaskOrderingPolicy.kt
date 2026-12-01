package com.leapsea.aibrowser.ui.downloads

import com.leapsea.aibrowser.domain.download.DownloadActiveSortOrder

/** 活动任务仅在状态分组变化时移动，进度上报不得改变同组顺序。 */
internal object DownloadTaskOrderingPolicy {

    fun sortActive(
        rows: List<DownloadTaskRow>,
        order: DownloadActiveSortOrder,
    ): List<DownloadTaskRow> = rows.sortedWith(
        compareBy<DownloadTaskRow> { priority(it.status, order) }
            // createdAt 是任务生命周期内的稳定键，不会被速度或进度回调改写。
            .thenByDescending(DownloadTaskRow::createdAt)
            // 毫秒内批量创建时使用随机任务 ID 固定同键顺序。
            .thenBy(DownloadTaskRow::taskId),
    )

    private fun priority(status: String, order: DownloadActiveSortOrder): Int = when (order) {
        DownloadActiveSortOrder.RUNNING_FIRST -> if (status == STATUS_QUEUED) 1 else 0
        DownloadActiveSortOrder.QUEUED_FIRST -> if (status == STATUS_QUEUED) 0 else 1
    }

    private const val STATUS_QUEUED = "QUEUED"
}
