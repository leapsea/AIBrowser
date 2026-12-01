package com.leapsea.aibrowser.domain.tabs

import org.junit.Assert.*
import org.junit.Test

/** 移动规划必须保持节点身份、选择和元数据，只改变目标组与连续位置。 */
class TabOrderPlannerTest {
    @Test fun crossingGroupReindexesBothSidesWithoutMutatingInput() {
        // 源组有两个页面，目标组已有页面，覆盖两边都需要补位的移动。
        val original = listOf(tab("a", "one", 0), tab("b", "one", 1), tab("c", "two", 0))
        val moved = TabOrderPlanner.move(original, "a", "two", 0)
        assertEquals(listOf("b", "a", "c"), moved.map { it.id })
        assertEquals(listOf(0, 0, 1), moved.map { it.position })
        // URL、标题、桌面模式和 active 不能因为更换 Profile 而被改写。
        assertEquals(original.first().copy(groupId = "two"), moved[1])
        // 规划是无副作用操作，提交失败后调用方仍能使用原快照。
        assertEquals("one", original.first().groupId)
    }

    @Test fun sameGroupClampsIndexAndPreservesActiveTab() {
        // 拖拽边界可以超出列表；夹取位置必须发生在删除源元素之后。
        val ordered = TabOrderPlanner.move(listOf(tab("a", "one", 0), tab("b", "one", 1)), "a", "one", 99)
        assertEquals(listOf("b", "a"), ordered.map { it.id })
        assertEquals(listOf(0, 1), ordered.map { it.position })
        assertEquals("a", ordered.single { it.active }.id)
    }

    @Test fun movingLastSourceTabProducesNoPhantomSourceRecord() {
        // 最后一个页面离开后源组没有占位记录，资源清理由提交后的宿主执行。
        val moved = TabOrderPlanner.move(listOf(tab("a", "one", 0)), "a", "two", -1)
        assertEquals(listOf("two"), moved.map { it.groupId })
        assertEquals(0, moved.single().position)
    }

    private fun tab(id: String, group: String, position: Int) = BrowserTabRecord(
        id, group, "https://example.com/$id", id, position, id == "a", true, 100L,
    )
}
