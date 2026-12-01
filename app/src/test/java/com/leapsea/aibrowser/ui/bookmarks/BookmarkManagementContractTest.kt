package com.leapsea.aibrowser.ui.bookmarks

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BookmarkManagementContractTest {
    // Result 是 Activity 边界前的纯值对象，因此这些断言无需 Robolectric 或设备。
    // URL 与变更信号同时编码，调用方可以一次返回中完成导航和首页刷新。
    @Test
    fun `result retains requested navigation and change state`() {
        // 编辑后立即打开是合法组合，两个字段都不能在构造时互相覆盖。
        val result = BookmarkManagementContract.Result("https://example.test", changed = true)

        assertTrue(result.openUrl == "https://example.test")
        assertTrue(result.changed)
    }

    @Test
    fun `result keeps explicit new tab and new group destinations`() {
        val newTab = BookmarkManagementContract.Result(
            openUrl = "https://example.test/tab",
            openTarget = BookmarkManagementContract.OpenTarget.NEW_TAB_CURRENT_GROUP,
        )
        val newGroup = BookmarkManagementContract.Result(
            openUrl = "https://example.test/group",
            openTarget = BookmarkManagementContract.OpenTarget.NEW_GROUP,
        )

        assertEquals(BookmarkManagementContract.OpenTarget.NEW_TAB_CURRENT_GROUP, newTab.openTarget)
        assertEquals(BookmarkManagementContract.OpenTarget.NEW_GROUP, newGroup.openTarget)
    }

    // 无变更返回仍显式携带 false，避免调用方把缺失值误认为一次数据修改。
    @Test
    fun `result defaults to no change`() {
        // 纯浏览并返回不能触发 Browser 对内置首页的额外 reload。
        assertFalse(BookmarkManagementContract.Result().changed)
    }

    // 旋转等配置重建只能恢复已写库后的信号，false 或缺失值都不能触发 Browser 刷新。
    @Test
    fun `restores only persisted changed signal after recreation`() {
        // null 模拟旧 Bundle 或首次创建，保证兼容路径也返回无变更。
        assertTrue(BookmarkManagementContract.restoredChanged(true))
        assertFalse(BookmarkManagementContract.restoredChanged(false))
        assertFalse(BookmarkManagementContract.restoredChanged(null))
    }
}
