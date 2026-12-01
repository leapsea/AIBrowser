package com.leapsea.aibrowser.domain.search

/**
 * 默认引擎是应用级偏好；页面 URL 仍是唯一可恢复的导航事实，不能反向从 URL 写入该偏好。
 */
interface SearchEngineSelectionRepository {
    fun loadSelectedId(): String?
    fun saveSelectedId(id: String)
    fun clearSelectedId()
}

object SearchEngineSelectionPolicy {
    // 首次使用和未明确保存偏好的安装统一使用 Bing，已保存 ID 仍优先。
    const val INITIAL_ENGINE_ID = "builtin-bing"

    /**
     * 默认值只能来自明确保存的 ID；首次安装的空偏好使用稳定内置 ID，绝不依赖可排序列表首项。
     * 已失效的非空 ID 返回 null，使调用方可以显式提示或修复，而不是悄悄改变用户选择。
     */
    fun selected(engines: List<SearchEngine>, selectedId: String?): SearchEngine? {
        val targetId = selectedId ?: INITIAL_ENGINE_ID
        return engines.firstOrNull { it.id == targetId }
    }

    /** 管理页初始化首次默认值，普通读取路径不可调用它以避免隐式写入偏好。 */
    fun initialSelectionId(engines: List<SearchEngine>, selectedId: String?): String? = when {
        selectedId != null -> selectedId
        engines.any { it.id == INITIAL_ENGINE_ID } -> INITIAL_ENGINE_ID
        else -> null
    }

    /** 删除默认项时使用原显示位置的后继，没有后继才取前驱；最后一项没有替代项。 */
    fun replacementAfterDelete(engines: List<SearchEngine>, deletingId: String): String? {
        val index = engines.indexOfFirst { it.id == deletingId }
        if (index == -1) return null
        return engines.getOrNull(index + 1)?.id ?: engines.getOrNull(index - 1)?.id
    }
}
