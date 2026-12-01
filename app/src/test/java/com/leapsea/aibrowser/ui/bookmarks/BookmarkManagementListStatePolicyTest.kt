package com.leapsea.aibrowser.ui.bookmarks

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BookmarkManagementListStatePolicyTest {
    // 失败不是空列表；无论搜索框随后发送多少次事件，重试界面都必须保留。
    @Test
    fun `load failure prevents search rendering until a successful retry`() {
        // 模拟 TextWatcher 在失败后继续触发时使用的同一 ERROR 状态。
        val failed = BookmarkManagementListStatePolicy.stateAfterLoad(succeeded = false)

        assertFalse(BookmarkManagementListStatePolicy.canRenderSearch(failed))
        // 成功重试创建新的 CONTENT 状态，才允许查询重新派生空态或匹配行。
        assertTrue(BookmarkManagementListStatePolicy.canRenderSearch(BookmarkManagementListStatePolicy.stateAfterLoad(succeeded = true)))
    }
}
