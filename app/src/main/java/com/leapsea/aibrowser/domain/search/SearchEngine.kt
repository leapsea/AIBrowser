package com.leapsea.aibrowser.domain.search

import com.leapsea.aibrowser.core.AppError
import com.leapsea.aibrowser.domain.ordering.DragEdgeAutoScrollPolicy
import com.leapsea.aibrowser.domain.ordering.StableIdDragOrderPolicy
import java.net.URI

data class SearchEngine(
    val id: String,
    val name: String,
    val searchUrlTemplate: String,
    val position: Int,
)

object DefaultSearchEngines {
    val all: List<SearchEngine> = listOf(
        SearchEngine("builtin-baidu", "Baidu", "https://www.baidu.com/s?wd={query}", 0),
        SearchEngine("builtin-bing", "Bing", "https://www.bing.com/search?q={query}", 1),
        SearchEngine("builtin-google", "Google", "https://www.google.com/search?q={query}", 2),
        SearchEngine("builtin-duckduckgo", "DuckDuckGo", "https://duckduckgo.com/?q={query}", 3),
        SearchEngine("builtin-brave", "Brave", "https://search.brave.com/search?q={query}", 4),
        SearchEngine(
            "builtin-github",
            "GitHub",
            "https://github.com/search?q={query}",
            5,
        ),
        SearchEngine(
            "builtin-yandex",
            "Yandex",
            "https://yandex.com/search/?text={query}",
            6,
        ),
    )
}

interface SearchEngineRepository {
    fun list(): List<SearchEngine>
    fun add(name: String, searchUrlTemplate: String): SearchEngine
    fun update(id: String, name: String, searchUrlTemplate: String): SearchEngine
    fun delete(id: String)
    fun reorder(idsInDisplayOrder: List<String>)
}

/**
 * 将拖拽结果转为可持久化的连续 position，同时拒绝 UI 丢失或重复条目的脏数据。
 * 该策略不读取数据库，因此可在写入前用同一规则保护无障碍上移、下移和触控拖拽。
 */
object SearchEngineOrderPolicy {
    fun orderedIds(current: List<SearchEngine>, idsInDisplayOrder: List<String>): List<String> {
        val currentIds = current.map(SearchEngine::id)
        if (currentIds.size != idsInDisplayOrder.size || idsInDisplayOrder.distinct().size != idsInDisplayOrder.size) {
            throw AppError.InvalidInput("搜索引擎排序无效")
        }
        if (currentIds.toSet() != idsInDisplayOrder.toSet()) {
            throw AppError.InvalidInput("搜索引擎排序不完整")
        }
        return idsInDisplayOrder
    }
}

/**
 * 平台拖拽以“进入某行”为目标，向下进入时应落在目标后，向上进入时应落在目标前。
 * 将此规则放在纯策略中，使触控拖拽和读屏的离散移动能共享完全相同的边界行为。
 */
object SearchEngineDragOrderPolicy {
    fun moveAtTarget(ids: List<String>, sourceId: String, targetId: String): List<String> =
        StableIdDragOrderPolicy.moveAtTarget(ids, sourceId, targetId)
}

/**
 * 长列表拖放靠近容器边缘时的自动滚动决策，不读取 View 状态以保持可预测和可单测。
 * 返回 0 表示不滚动；非零值是下一小步 scrollBy 的 dy，调用方负责记录节流时间。
 */
object SearchEngineDragAutoScrollPolicy {
    fun delta(
        pointerScreenY: Int,
        containerTop: Int,
        containerBottom: Int,
        thresholdPx: Int,
        stepPx: Int,
        nowMs: Long,
        lastScrollMs: Long,
        cooldownMs: Long,
    ): Int = DragEdgeAutoScrollPolicy.delta(
        pointerPosition = pointerScreenY,
        containerStart = containerTop,
        containerEnd = containerBottom,
        thresholdPx = thresholdPx,
        stepPx = stepPx,
        nowMs = nowMs,
        lastScrollMs = lastScrollMs,
        cooldownMs = cooldownMs,
    )
}

data class ValidatedSearchEngine(
    val name: String,
    val searchUrlTemplate: String,
)

object SearchEnginePolicy {
    const val QUERY_PLACEHOLDER = "{query}"

    fun validate(name: String, searchUrlTemplate: String): ValidatedSearchEngine {
        val normalizedName = name.trim()
        if (normalizedName.isBlank() || normalizedName.length > MAX_NAME_LENGTH) {
            throw AppError.InvalidInput("搜索引擎名称必须为 1–$MAX_NAME_LENGTH 个字符")
        }
        val normalizedTemplate = searchUrlTemplate.trim()
        if (!normalizedTemplate.contains(QUERY_PLACEHOLDER)) {
            throw AppError.InvalidInput("搜索 URL 必须包含 $QUERY_PLACEHOLDER")
        }
        val probeUrl = normalizedTemplate.replace(QUERY_PLACEHOLDER, "aibrowser")
        val uri = runCatching { URI(probeUrl) }.getOrNull()
        if (uri?.scheme?.lowercase() !in setOf("http", "https") || uri?.host.isNullOrBlank()) {
            throw AppError.InvalidInput("搜索 URL 必须是有效的 HTTP(S) 地址")
        }
        if (uri?.userInfo != null) {
            throw AppError.InvalidInput("搜索 URL 不允许包含用户凭据")
        }
        return ValidatedSearchEngine(normalizedName, normalizedTemplate)
    }

    private const val MAX_NAME_LENGTH = 40
}
