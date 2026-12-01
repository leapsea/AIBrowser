package com.leapsea.aibrowser.data.download.tasks

import com.leapsea.aibrowser.domain.download.tasks.DownloadTaskStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadTaskStatePolicyTest {
    @Test
    fun `only queued matching generation can be claimed`() {
        // 正例固定 QUEUED+同代，两个反例分别只改变代际和状态。
        assertTrue(DownloadTaskStatePolicy.canClaim(DownloadTaskStatus.QUEUED, 3, 3))
        assertFalse(DownloadTaskStatePolicy.canClaim(DownloadTaskStatus.QUEUED, 2, 3))
        assertFalse(DownloadTaskStatePolicy.canClaim(DownloadTaskStatus.RUNNING, 3, 3))
        // RUNNING 不能被第二个系统执行实例重复 claim，即使它看到相同 generation。
    }

    @Test
    fun `late worker requires generation token and active worker state`() {
        // 任意一个维度不匹配都应让 SQL CAS 失败，防止取消/重试后旧 Worker 回写。
        assertTrue(DownloadTaskStatePolicy.canWorkerWrite(DownloadTaskStatus.RUNNING, 4, 4, "new", "new"))
        assertFalse(DownloadTaskStatePolicy.canWorkerWrite(DownloadTaskStatus.RUNNING, 3, 4, "old", "old"))
        assertFalse(DownloadTaskStatePolicy.canWorkerWrite(DownloadTaskStatus.RUNNING, 4, 4, "old", "new"))
        assertFalse(DownloadTaskStatePolicy.canWorkerWrite(DownloadTaskStatus.CANCELLED, 4, 4, "new", "new"))
        // CANCELLED 即使代际和 token 偶然相同也不能重新开放 Worker 写入。
    }
}
