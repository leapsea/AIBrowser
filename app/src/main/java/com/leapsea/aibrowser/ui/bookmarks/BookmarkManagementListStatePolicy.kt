package com.leapsea.aibrowser.ui.bookmarks

/** 把读取失败与空列表分开，避免搜索输入把可恢复错误伪装成“没有收藏”。 */
object BookmarkManagementListStatePolicy {
    enum class LoadState { CONTENT, ERROR }

    // 只有仓储读取成功才允许搜索过滤；失败时必须持续展示重试路径。
    fun stateAfterLoad(succeeded: Boolean): LoadState = if (succeeded) LoadState.CONTENT else LoadState.ERROR

    // TextWatcher 可在错误态继续触发，但渲染层必须忽略它以稳定保留错误反馈。
    fun canRenderSearch(state: LoadState): Boolean = state == LoadState.CONTENT
}
