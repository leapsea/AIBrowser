package com.leapsea.aibrowser.ui.bookmarks

import com.leapsea.aibrowser.domain.bookmarks.HomePagePolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BookmarkManagementEditorErrorPolicyTest {
    // 策略只分类反馈目标，不承担仓储重试或文案选择，避免 UI 测试依赖 Android Dialog。
    // 从真实 URL 规范化策略取异常，防止测试与生产策略使用各自的固定错误文案。
    @Test
    fun `marks HomePagePolicy invalid URL as a url field error`() {
        val validationError = runCatching { HomePagePolicy.customUrl("http://") }.exceptionOrNull()
            ?: error("Expected invalid HTTP(S) URL")

        assertTrue(BookmarkManagementEditorErrorPolicy.isUrlValidationError(validationError))
    }

    // 未知异常没有可定位的用户输入原因，因此不能把合法 URL 错误标红。
    @Test
    fun `keeps unexpected failures at dialog feedback level`() {
        // 任意 RuntimeException 都覆盖非 URL 规范化异常边界。
        assertFalse(BookmarkManagementEditorErrorPolicy.isUrlValidationError(IllegalStateException("unexpected")))
    }
}
