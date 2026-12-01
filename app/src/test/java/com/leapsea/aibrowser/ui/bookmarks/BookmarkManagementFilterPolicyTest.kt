package com.leapsea.aibrowser.ui.bookmarks

import com.leapsea.aibrowser.domain.bookmarks.Bookmark
import org.junit.Assert.assertEquals
import org.junit.Test

class BookmarkManagementFilterPolicyTest {
    // 搜索必须保留仓储顺序，避免输入关键字后收藏列表发生隐式重新排序。
    @Test
    fun `filters title and url without changing repository order`() {
        // title 和 URL 都是可发现字段，任何一项命中都应保留该行。
        // first 与 second 的匹配来源不同，用来防止实现只搜索其中一个字段。
        val first = bookmark("first", "Alpha", "https://one.test/docs")
        val second = bookmark("second", "Beta", "https://two.test/alpha")
        val third = bookmark("third", "Gamma", "https://three.test")

        assertEquals(
            listOf(first, second),
            // 结果按 first、second 而非按匹配字段或标题排序，直接防回归到展示层重排。
            BookmarkManagementFilterPolicy.filter(listOf(first, second, third), "ALPHA"),
        )
    }

    // 空白查询等价于未筛选，直接返回输入快照以保留仓储给出的稳定顺序。
    @Test
    fun `blank query returns every bookmark`() {
        // 空格不应产生“无结果”，否则清空输入前的过渡状态会误导用户。
        // 断言使用同一对象序列，覆盖“保留仓储顺序”的空查询分支。
        val items = listOf(bookmark("first", "Alpha", "https://one.test"))

        // 结果值相等即可验证全部条目仍在；本测试不把 data class 相等误表述为引用相同。
        assertEquals(items, BookmarkManagementFilterPolicy.filter(items, "  "))
    }

    private fun bookmark(id: String, title: String, url: String) = Bookmark(
        id = id,
        url = url,
        title = title,
        createdAtEpochMs = 1,
        updatedAtEpochMs = 1,
    )
}
