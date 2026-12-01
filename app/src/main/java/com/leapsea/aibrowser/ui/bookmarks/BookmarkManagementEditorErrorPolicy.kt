package com.leapsea.aibrowser.ui.bookmarks

import com.leapsea.aibrowser.core.AppError

/** 编辑弹窗只把可由 URL 输入修复的错误锚定到该输入框。 */
object BookmarkManagementEditorErrorPolicy {
    // 此策略只用于 HomePagePolicy 的同步规范化边界；仓储异常绝不会传入这里。
    // 调用方先完成 URL 验证再读取或更新仓储，避免依赖可变的本地化异常消息分类。
    fun isUrlValidationError(error: Throwable): Boolean = error is AppError.InvalidInput
}
