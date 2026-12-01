package com.leapsea.aibrowser.domain.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchEngineSelectionPolicyTest {
    // 不使用 builtin-bing 的夹具覆盖旧的“首项即默认”回退，排序调整会首先暴露该回归。
    private val engines = listOf(
        // 列表顺序刻意不包含内置默认项，验证策略绝不把首项当作默认。
        SearchEngine("first", "First", "https://first.test/?q={query}", 0),
        SearchEngine("second", "Second", "https://second.test/?q={query}", 1),
    )

    @Test
    fun `selection resolves exact id and never infers first item`() {
        // 读取路径不产生写入；无效或缺失偏好也不能因排序变化而改变默认值。
        assertEquals("second", SearchEngineSelectionPolicy.selected(engines, "second")?.id)
        // 非空失效 ID 是数据异常，不得伪装成用户没有设置过默认项。
        assertNull(SearchEngineSelectionPolicy.selected(engines, "missing"))
        // 空偏好只会检查固定 builtin-bing，而本夹具没有它，因此仍应保持未选择。
        assertNull(SearchEngineSelectionPolicy.selected(engines, null))
        // 空列表始终没有默认项，调用方必须禁用搜索而不是构造不存在的 URL。
        assertNull(SearchEngineSelectionPolicy.selected(emptyList(), "second"))
    }

    @Test
    fun `null preference initializes only stable builtin bing`() {
        val reordered = listOf(
            SearchEngine("second", "Second", "https://second.test/?q={query}", 0),
            SearchEngine("builtin-bing", "Bing", "https://www.bing.com/search?q={query}", 1),
        )
        // 固定 ID 存在时，顺序变化不会改变首次默认项。
        assertEquals("builtin-bing", SearchEngineSelectionPolicy.selected(reordered, null)?.id)
        assertEquals("builtin-bing", SearchEngineSelectionPolicy.initialSelectionId(reordered, null))
    }

    @Test
    fun `deleting default chooses next then previous and clears last`() {
        val three = listOf(
            SearchEngine("first", "First", "https://first.test/?q={query}", 0),
            SearchEngine("second", "Second", "https://second.test/?q={query}", 1),
            SearchEngine("third", "Third", "https://third.test/?q={query}", 2),
        )
        // 删除中间项优先沿用显示顺序中的后继，末项才取前驱。
        assertEquals("third", SearchEngineSelectionPolicy.replacementAfterDelete(three, "second"))
        // 最后位置没有后继时才选择前驱，避免列表中部删除后向前跳转。
        assertEquals("second", SearchEngineSelectionPolicy.replacementAfterDelete(three, "third"))
        // 最后一个条目被删后返回 null，仓储应明确清除偏好键而非写入空字符串。
        assertNull(SearchEngineSelectionPolicy.replacementAfterDelete(three.take(1), "first"))
    }
}
