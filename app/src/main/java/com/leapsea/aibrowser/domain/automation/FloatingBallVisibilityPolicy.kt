package com.leapsea.aibrowser.domain.automation

/**
 * AI 悬浮球只在当前页面有可执行的 AI 任务（内置站点任务或匹配的结构化规则），
 * 或当前 Tab 正在运行任务时显示；其他网页不展示无动作可选的入口。
 */
object FloatingBallVisibilityPolicy {
    fun isVisible(
        internalHome: Boolean,
        tabPanelVisible: Boolean,
        hasPageAutomation: Boolean,
        currentTabTaskActive: Boolean,
    ): Boolean {
        // 首页与 Tab 面板优先隐藏，避免遮挡首页搜索框与列表底部操作。
        if (internalHome || tabPanelVisible) return false
        return hasPageAutomation || currentTabTaskActive
    }
}
