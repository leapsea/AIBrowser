package com.leapsea.aibrowser.ui.networkrequests

import com.leapsea.aibrowser.domain.networkrequests.NetworkRequestRecord
import com.leapsea.aibrowser.domain.networkrequests.NetworkResourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 搜索仅检查审计元数据，不依赖 Android 界面或真实网络请求。 */
class NetworkRequestSearchTest {
    @Test
    fun `matches request metadata with trimmed case insensitive text`() {
        val record = record(
            url = "https://cdn.example.test/assets/PLAYER.js?version=2",
            method = "GET",
        )

        // 地址、请求方式与资源类型均可直接定位列表中的同一条记录。
        listOf(" PLAYER.js ", "CDN.EXAMPLE", " get ", "script")
            .forEach { assertTrue(it, NetworkRequestSearch.matches(record, it)) }
        // 空查询表示显示全部，未知词则不能误匹配到这条记录。
        assertTrue(NetworkRequestSearch.matches(record, "   "))
        assertFalse(NetworkRequestSearch.matches(record, "not-present"))
    }

    @Test
    fun `keyword and type filter select the same visible snapshot`() {
        val records = listOf(
            record(id = 1, url = "https://example.test/app.js", resourceType = NetworkResourceType.SCRIPT),
            record(id = 2, url = "https://example.test/app.png", resourceType = NetworkResourceType.IMAGE),
            record(id = 3, url = "https://example.test/other.js", resourceType = NetworkResourceType.SCRIPT),
        )

        // 关键词变化不修改原列表；类型筛选和搜索在同一投影中取交集。
        assertEquals(listOf(1L, 2L), NetworkRequestSearch.select(records, NetworkRequestFilter.ALL, "app").map { it.id })
        assertEquals(listOf(1L), NetworkRequestSearch.select(records, NetworkRequestFilter.SCRIPT, "app").map { it.id })
        // 清空搜索词恢复原顺序，点击行仍能指向原始记录 ID。
        assertEquals(records, NetworkRequestSearch.select(records, NetworkRequestFilter.ALL, ""))
        assertEquals(3, records.size)
    }

    /** 只构造搜索所需字段，避免测试依赖记录仓储。 */
    private fun record(
        id: Long = 1,
        url: String,
        method: String = "GET",
        resourceType: NetworkResourceType = NetworkResourceType.SCRIPT,
    ) = NetworkRequestRecord(
        id = id,
        url = url,
        method = method,
        mainFrame = false,
        capturedAtEpochMs = 0L,
        resourceType = resourceType,
    )
}
