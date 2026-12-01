package com.leapsea.aibrowser.domain.tabs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 槽位算法不依赖 Android WebView，JVM 测试可以稳定验证 LRU 和固定边界。 */
class TabWebViewPoolPolicyTest {
    @Test
    fun `stored size is bounded to supported choices`() {
        // 读取时向边界收敛，合法中间值必须保持不变。
        assertEquals(TabWebViewPoolPolicy.MIN_SIZE, TabWebViewPoolPolicy.normalizeStored(1))
        assertEquals(TabWebViewPoolPolicy.BALANCED_SIZE, TabWebViewPoolPolicy.normalizeStored(4))
        assertEquals(TabWebViewPoolPolicy.MAX_SIZE, TabWebViewPoolPolicy.normalizeStored(9))
    }

    @Test
    fun `oldest ordinary background tab is evicted when over limit`() {
        // active 虽然最旧但不可驱逐，automation 同样必须保留。
        val entries = listOf(
            entry("active", order = 1, active = true),
            entry("automation", order = 2, pinned = true),
            entry("old", order = 3),
            entry("recent", order = 4),
        )

        assertEquals(
            "old",
            TabWebViewPoolPolicy.evictionCandidate(entries, TabWebViewPoolPolicy.MIN_SIZE),
        )
    }

    @Test
    fun `active and automation tabs may temporarily exceed configured capacity`() {
        // 没有普通后台页时必须返回 null，不能为严格配额破坏任务。
        val entries = listOf(
            entry("active", order = 1, active = true),
            entry("task-a", order = 2, pinned = true),
            entry("task-b", order = 3, pinned = true),
            entry("task-c", order = 4, pinned = true),
        )

        assertNull(TabWebViewPoolPolicy.evictionCandidate(entries, TabWebViewPoolPolicy.MIN_SIZE))
    }

    // 工厂只暴露用例关心的策略字段，使用默认值减少场景噪声。
    private fun entry(
        id: String,
        order: Long,
        active: Boolean = false,
        pinned: Boolean = false,
    ) = TabWebViewPoolEntry(id, order, active, pinned)
}
