package com.leapsea.aibrowser.domain.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchCandidateSwitchPolicyTest {
    @Test
    fun `uses dirty query but preserves committed query for a blank draft`() {
        // 切换候选必须用用户已编辑的 query，不能静默回退为页面 URL 或旧 query。
        assertEquals("new query", SearchCandidateSwitchPolicy.queryForSwitch(" new query ", "old query"))
        assertEquals("old query", SearchCandidateSwitchPolicy.queryForSwitch(" ", "old query"))
    }

    @Test
    fun `does not reinterpret an absolute http draft as a query`() {
        // 地址栏绝对 URL 属于 Go 路径，候选点击不应劫持为新的搜索请求。
        assertNull(SearchCandidateSwitchPolicy.queryForSwitch("https://example.test/path", "old query"))
        // 不同大小写的 scheme 仍是绝对 HTTP URL。
        assertNull(SearchCandidateSwitchPolicy.queryForSwitch("HTTP://example.test", "old query"))
    }
}
