package com.leapsea.aibrowser.domain.translation

/**
 * 本地文本翻译端口。Domain 不依赖 ML Kit Task，具体模型下载与生命周期由 Data 实现封装。
 */
interface TextTranslationEngine : AutoCloseable {
    /**
     * 为当前网页源语言准备 Translator。模型下载由独立管理入口显式完成，本端口不拥有下载策略。
     */
    fun prepare(sourceLanguageTag: String, callback: (Result<Unit>) -> Unit)

    fun translate(text: String, callback: (Result<String>) -> Unit)

    override fun close()
}

data class PageTextSegment(
    val id: Int,
    val text: String,
)

data class ExtractedPageText(
    val segments: List<PageTextSegment>,
    val truncated: Boolean,
)

object TranslationTextPolicy {
    /** 保留 DOM 文本节点的边界空白，避免行内元素翻译后粘连。 */
    fun translatableCore(text: String): String = text.trim()

    fun restoreBoundaryWhitespace(original: String, translatedCore: String): String {
        val firstContent = original.indexOfFirst { !it.isWhitespace() }
        if (firstContent < 0) return original
        val lastContent = original.indexOfLast { !it.isWhitespace() }
        return original.substring(0, firstContent) + translatedCore.trim() + original.substring(lastContent + 1)
    }
}
