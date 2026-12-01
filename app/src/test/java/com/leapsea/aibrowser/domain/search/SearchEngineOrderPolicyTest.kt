package com.leapsea.aibrowser.domain.search

import com.leapsea.aibrowser.core.AppError
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchEngineOrderPolicyTest {
    private val engines = listOf(
        SearchEngine("one", "One", "https://one.test/?q={query}", 0),
        SearchEngine("two", "Two", "https://two.test/?q={query}", 1),
        SearchEngine("three", "Three", "https://three.test/?q={query}", 2),
    )

    @Test
    fun `reorder accepts a complete unique id set`() {
        // position 与默认选择没有耦合，策略只校验列表完整性并保留 UI 给出的顺序。
        // 该用例模拟用户跨越多个行后的最终 drop，而不是逐帧移动产生的中间状态。
        assertEquals(
            listOf("three", "one", "two"),
            SearchEngineOrderPolicy.orderedIds(engines, listOf("three", "one", "two")),
        )
    }

    @Test(expected = AppError.InvalidInput::class)
    fun `reorder rejects duplicate ids`() {
        // 重复 ID 会覆盖同一个 position，必须在事务写入前拒绝。
        // 校验失败交给调用者回绘数据库顺序，不允许 UI 保留不一致的临时排列。
        SearchEngineOrderPolicy.orderedIds(engines, listOf("one", "one", "three"))
    }

    @Test(expected = AppError.InvalidInput::class)
    fun `reorder rejects incomplete ids`() {
        // 丢失条目会让用户不可见的行残留旧 position，不能作为有效排序持久化。
        // 未知 ID 和长度不匹配都走同一个安全失败分支，防止客户端伪造排序集合。
        SearchEngineOrderPolicy.orderedIds(engines, listOf("one", "two"))
    }

    @Test
    fun `drag target semantics preserve down after and up before`() {
        val ids = listOf("A", "B", "C", "D")
        // A 进入 C 时落在 C 后，覆盖跨多行向下拖动和相邻向下拖动。
        assertEquals(listOf("B", "C", "A", "D"), SearchEngineDragOrderPolicy.moveAtTarget(ids, "A", "C"))
        assertEquals(listOf("A", "C", "B", "D"), SearchEngineDragOrderPolicy.moveAtTarget(ids, "B", "C"))
        // C 进入 A 时落在 A 前，覆盖跨多行向上和相邻向上拖动。
        assertEquals(listOf("C", "A", "B", "D"), SearchEngineDragOrderPolicy.moveAtTarget(ids, "C", "A"))
        assertEquals(listOf("A", "C", "B", "D"), SearchEngineDragOrderPolicy.moveAtTarget(ids, "C", "B"))
    }

    @Test
    fun `drag handles first last and unknown ids without losing rows`() {
        val ids = listOf("A", "B", "C")
        // 首尾之间使用相同目标规则，返回列表仍包含每个 ID 恰好一次。
        assertEquals(listOf("B", "C", "A"), SearchEngineDragOrderPolicy.moveAtTarget(ids, "A", "C"))
        assertEquals(listOf("C", "A", "B"), SearchEngineDragOrderPolicy.moveAtTarget(ids, "C", "A"))
        // 无效来源或目标不改变既有顺序，取消/异常事件不会因此丢失一行。
        assertEquals(ids, SearchEngineDragOrderPolicy.moveAtTarget(ids, "missing", "A"))
        assertEquals(ids, SearchEngineDragOrderPolicy.moveAtTarget(ids, "A", "missing"))
    }

    @Test
    fun `edge auto scroll uses threshold direction and cooldown`() {
        // 指针靠近顶部向上滚，靠近底部向下滚；中间区域不改变列表位置。
        assertEquals(-24, SearchEngineDragAutoScrollPolicy.delta(105, 100, 500, 64, 24, 200, 0, 80))
        assertEquals(24, SearchEngineDragAutoScrollPolicy.delta(495, 100, 500, 64, 24, 200, 0, 80))
        assertEquals(0, SearchEngineDragAutoScrollPolicy.delta(300, 100, 500, 64, 24, 200, 0, 80))
        // 高频 LOCATION 不应叠加多次滚动；冷却期结束后同一边缘继续滚动。
        assertEquals(0, SearchEngineDragAutoScrollPolicy.delta(495, 100, 500, 64, 24, 50, 0, 80))
        assertEquals(24, SearchEngineDragAutoScrollPolicy.delta(495, 100, 500, 64, 24, 80, 0, 80))
    }
}
