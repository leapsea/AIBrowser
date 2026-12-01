package com.leapsea.aibrowser.ui.networkrequests

import com.leapsea.aibrowser.domain.networkrequests.NetworkRequestRecord
import com.leapsea.aibrowser.domain.networkrequests.NetworkResourceType
import org.junit.Assert.assertEquals
import org.junit.Test

/** 纯排序测试不依赖 LiveData 或 Android 主线程。 */
class NetworkRequestDisplayOrderTest {
    @Test
    fun `records are ordered by newest timestamp and stable id fallback`() {
        val records = listOf(
            record(id = 1L, capturedAtEpochMs = 100L),
            record(id = 2L, capturedAtEpochMs = 300L),
            record(id = 3L, capturedAtEpochMs = 300L),
            record(id = 4L, capturedAtEpochMs = 200L),
        )

        // 同毫秒内后记录的 ID 更大，应继续排在前面。
        val orderedIds = NetworkRequestDisplayOrder.newestFirst(records).map(NetworkRequestRecord::id)

        assertEquals(listOf(3L, 2L, 4L, 1L), orderedIds)
    }

    /** 只填充排序策略需要的时间与 ID，其他字段保持中性。 */
    private fun record(id: Long, capturedAtEpochMs: Long) = NetworkRequestRecord(
        id = id,
        url = "https://example.test/$id.js",
        method = "GET",
        mainFrame = false,
        capturedAtEpochMs = capturedAtEpochMs,
        resourceType = NetworkResourceType.SCRIPT,
    )
}
