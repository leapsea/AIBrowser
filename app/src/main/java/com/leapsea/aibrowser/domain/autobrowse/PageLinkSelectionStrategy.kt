package com.leapsea.aibrowser.domain.autobrowse

/** 受约束的、源自 DOM 的链接候选；刻意不包含原始 HTML 与 Cookie。 */
data class PageLinkCandidate(
    val id: String,
    val url: String,
    val text: String,
    val surroundingText: String,
    val sourceIndex: Int,
)

data class PageLinkSelectionRequest(
    val pageUrl: String,
    val pageTitle: String,
    val instruction: String,
    val candidates: List<PageLinkCandidate>,
)

data class SelectedPageLink(
    val candidateId: String,
    val score: Double,
    val reasonCode: String,
)

/**
 * 本地模型、正则匹配器或确定性排序算法的扩展端口。实现只负责选出候选 ID，导航始终由引擎控制。
 */
interface PageLinkSelectionStrategy {
    fun select(request: PageLinkSelectionRequest): List<SelectedPageLink>
}
