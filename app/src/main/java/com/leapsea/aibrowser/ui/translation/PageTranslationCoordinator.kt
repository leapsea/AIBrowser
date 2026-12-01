package com.leapsea.aibrowser.ui.translation

import android.webkit.WebView
import com.leapsea.aibrowser.domain.translation.ExtractedPageText
import com.leapsea.aibrowser.domain.translation.PageTextSegment
import com.leapsea.aibrowser.domain.translation.TextTranslationEngine
import com.leapsea.aibrowser.domain.translation.TranslationTextPolicy

/**
 * Activity 范围的 Tab 翻译协调器。开关、状态和导航 generation 全部以 tabId 隔离；
 * 调用方只允许把当前可见 Tab 传给 onTabActivated、onPageReady 与 pollDynamicContent。
 *
 * Coordinator 不保存 Activity 或 Context，只持有调用方负责关闭的 Translator 端口。
 * 同一个 Translator 串行处理当前 Tab 的文本段，其他 Tab 的 generation 在切换时立即失效。
 * 页面脚本只返回有界纯文本；网站导航、模型任务和 WebView 回调都必须再次验证 generation。
 * MONITORING 表示模型已就绪且 MutationObserver 已安装，不代表后台 Tab 会主动执行轮询。
 */
class PageTranslationCoordinator(
    private val engine: TextTranslationEngine,
    private val listener: Listener,
) : AutoCloseable {
    enum class State { IDLE, PREPARING_MODEL, EXTRACTING, TRANSLATING, MONITORING }
    enum class Failure { MODEL_PREPARATION, EXTRACTION, TRANSLATION, PAGE_CHANGED, RESTORE }

    interface Listener {
        fun onStateChanged(tabId: String, state: State)
        fun onCompleted(tabId: String, translatedCount: Int, truncated: Boolean)
        fun onNoTranslatableText(tabId: String)
        fun onFailure(tabId: String, failure: Failure)
    }

    // state 只描述每个 Tab 当前流水线阶段，开关状态必须由 enabledTabs 独立持有。
    private val states = mutableMapOf<String, State>()
    // 每次导航、关闭开关和 Tab 切换都会递增，用于丢弃无法取消的异步 Task 回调。
    private val generations = mutableMapOf<String, Long>()
    // 集合仅存于当前 Activity 生命周期，进程重建不会静默恢复网页写入行为。
    private val enabledTabs = linkedSetOf<String>()
    // 归因栏只在确有译文写入当前文档后显示，空页面不会误报已翻译。
    private val translatedTabs = linkedSetOf<String>()
    // 每个 Tab 保留其当前文档的识别结果；导航后立即清除，不能沿用旧网页语种。
    private val sourceLanguageTags = mutableMapOf<String, String>()
    // 远端 clientId 同时只持有一个语种组合，切回不同源语言的 Tab 时需要重新准备。
    private var preparedSourceLanguageTag: String? = null
    private var closed = false

    fun state(tabId: String?): State = tabId?.let(states::get) ?: State.IDLE

    fun isEnabled(tabId: String?): Boolean = tabId != null && tabId in enabledTabs

    fun hasEnabledTabs(): Boolean = enabledTabs.isNotEmpty()

    fun hasTranslatedContent(tabId: String?): Boolean = tabId != null && tabId in translatedTabs

    fun hasResolvedSourceLanguage(tabId: String): Boolean = sourceLanguageTags[tabId] != null

    fun resolvedSourceLanguageTag(tabId: String?): String? = tabId?.let(sourceLanguageTags::get)

    /**
     * 开启后立即处理当前文档；关闭时尽力恢复仍由翻译器持有的文本节点。
     * 网站已经自行改写的节点不会被 restore 覆盖，避免回滚前端框架的最新状态。
     */
    fun setEnabled(
        tabId: String,
        webView: WebView,
        enabled: Boolean,
        sourceLanguageTag: String? = null,
    ) {
        if (closed) return
        if (enabled) {
            val sourceTag = sourceLanguageTag ?: run {
                listener.onFailure(tabId, Failure.EXTRACTION)
                return
            }
            if (!enabledTabs.add(tabId)) return
            sourceLanguageTags[tabId] = sourceTag
            start(tabId, webView, sourceTag, announceNoText = true)
            return
        }
        if (!enabledTabs.remove(tabId)) return
        sourceLanguageTags.remove(tabId)
        translatedTabs.remove(tabId)
        val generation = nextGeneration(tabId)
        updateState(tabId, State.IDLE)
        webView.evaluateJavascript(PageTranslationScriptFactory.restore()) { raw ->
            if (!isCurrent(tabId, generation)) return@evaluateJavascript
            if (!PageTranslationDomResultCodec.decodeBoolean(raw)) {
                listener.onFailure(tabId, Failure.RESTORE)
            }
        }
    }

    /**
     * 主文档开始加载时取消旧回调，但保留当前 Tab 的开关。
     * 新文档必须等待 onPageReady，不能在空 body 或旧页面销毁阶段抽取文本。
     */
    fun onPageStarted(tabId: String) {
        if (closed) return
        nextGeneration(tabId)
        translatedTabs.remove(tabId)
        sourceLanguageTags.remove(tabId)
        updateState(tabId, State.IDLE)
    }

    /**
     * 完整页面完成后仅由当前可见 Tab 调用。
     * 后台 Tab 不会准备模型、扫描 DOM 或发起新的翻译段任务。
     */
    fun onPageReady(
        tabId: String,
        webView: WebView,
        sourceLanguageTag: String,
        announceNoText: Boolean,
    ) {
        if (closed || tabId !in enabledTabs) return
        sourceLanguageTags[tabId] = sourceLanguageTag
        start(tabId, webView, sourceLanguageTag, announceNoText)
    }

    /**
     * 返回一个已开启的 Tab 时补偿后台期间的导航或动态内容。
     * IDLE 重启整条流水线，MONITORING 只做轻量 dirty 探测。
     */
    fun onTabActivated(tabId: String, webView: WebView) {
        if (closed || tabId !in enabledTabs) return
        val sourceTag = sourceLanguageTags[tabId] ?: return
        when (state(tabId)) {
            State.IDLE -> start(tabId, webView, sourceTag, announceNoText = false)
            State.MONITORING -> pollDynamicContent(tabId, webView)
            else -> Unit
        }
    }

    /**
     * 切换 Tab 时取消其他 Tab 的在途回调。
     * 开关仍按原 tabId 保留，重新激活后才允许继续调用 Translator。
     */
    fun onActiveTabChanged(activeTabId: String) {
        if (closed) return
        enabledTabs.filterNot { it == activeTabId }.forEach { tabId ->
            // MONITORING 也可能已排队 evaluateJavascript 回调；切到后台时统一作废，
            // 否则 dirty 探测在切 Tab 后返回仍可进入 extract/translate。
            nextGeneration(tabId)
            updateState(tabId, State.IDLE)
        }
    }

    /** 实例被 LRU 回收或 renderer 终止时仅作废 DOM 回调，保留 Tab 的用户翻译开关。 */
    fun onWebViewReleased(tabId: String) {
        if (closed) return
        nextGeneration(tabId)
        translatedTabs.remove(tabId)
        sourceLanguageTags.remove(tabId)
        updateState(tabId, State.IDLE)
    }

    /**
     * SPA URL 变化发生在同一 document 中，先恢复旧节点，再启动新一轮翻译。
     * 若来源 Tab 已退到后台，只保留 IDLE，等待再次被选中。
     */
    fun onPageLocationChanged(
        tabId: String,
        webView: WebView,
        active: Boolean,
        onRestored: () -> Unit,
    ) {
        if (closed) return
        val enabled = tabId in enabledTabs
        val generation = nextGeneration(tabId)
        translatedTabs.remove(tabId)
        sourceLanguageTags.remove(tabId)
        updateState(tabId, State.IDLE)
        if (!enabled) return
        webView.evaluateJavascript(PageTranslationScriptFactory.restore()) {
            if (!isCurrent(tabId, generation) || !enabled || !active) return@evaluateJavascript
            onRestored()
        }
    }

    /**
     * 轻量探测 MutationObserver 标记。
     * 只有 dirty=true 才重新扫描文本节点，忙碌阶段不会重入。
     */
    fun pollDynamicContent(tabId: String, webView: WebView) {
        if (closed || tabId !in enabledTabs || state(tabId) != State.MONITORING) return
        val generation = generations[tabId] ?: return
        webView.evaluateJavascript(PageTranslationScriptFactory.hasPendingMutation()) { raw ->
            if (!isCurrent(tabId, generation) || state(tabId) != State.MONITORING) {
                return@evaluateJavascript
            }
            if (PageTranslationDomResultCodec.decodeBoolean(raw)) {
                extract(tabId, webView, generation, announceNoText = false)
            }
        }
    }

    fun onTabClosed(tabId: String) {
        enabledTabs.remove(tabId)
        translatedTabs.remove(tabId)
        sourceLanguageTags.remove(tabId)
        generations.remove(tabId)
        states.remove(tabId)
    }

    override fun close() {
        // Activity 销毁后所有回调都会因 closed 失效，再释放 Translator 原生资源。
        if (closed) return
        closed = true
        states.clear()
        generations.clear()
        enabledTabs.clear()
        translatedTabs.clear()
        sourceLanguageTags.clear()
        engine.close()
    }

    private fun start(
        tabId: String,
        webView: WebView,
        sourceLanguageTag: String,
        announceNoText: Boolean,
    ) {
        // 模型准备和页面 generation 绑定；导航发生后即使下载完成也不能触碰新文档。
        if (closed || tabId !in enabledTabs || state(tabId) != State.IDLE) return
        val generation = nextGeneration(tabId)
        if (preparedSourceLanguageTag == sourceLanguageTag) {
            extract(tabId, webView, generation, announceNoText)
            return
        }
        updateState(tabId, State.PREPARING_MODEL)
        engine.prepare(sourceLanguageTag) { prepared ->
            if (!isCurrent(tabId, generation) || tabId !in enabledTabs) return@prepare
            prepared.fold(
                onSuccess = {
                    preparedSourceLanguageTag = sourceLanguageTag
                    extract(tabId, webView, generation, announceNoText)
                },
                onFailure = { fail(tabId, Failure.MODEL_PREPARATION) },
            )
        }
    }

    private fun extract(
        tabId: String,
        webView: WebView,
        generation: Long,
        announceNoText: Boolean,
    ) {
        // evaluateJavascript 的 JSON 外层编码由 Codec 统一解包，页面不能返回可执行对象。
        updateState(tabId, State.EXTRACTING)
        webView.evaluateJavascript(PageTranslationScriptFactory.extractPending()) { raw ->
            if (!isCurrent(tabId, generation) || tabId !in enabledTabs) return@evaluateJavascript
            val extracted = PageTranslationDomResultCodec.decodeExtraction(raw)
                ?: return@evaluateJavascript fail(tabId, Failure.EXTRACTION)
            if (extracted.segments.isEmpty()) {
                updateState(tabId, State.MONITORING)
                if (announceNoText && !hasTranslatedContent(tabId)) listener.onNoTranslatableText(tabId)
                return@evaluateJavascript
            }
            updateState(tabId, State.TRANSLATING)
            translateNext(tabId, webView, generation, extracted, 0, ArrayList(extracted.segments.size))
        }
    }

    private fun translateNext(
        tabId: String,
        webView: WebView,
        generation: Long,
        extracted: ExtractedPageText,
        index: Int,
        translated: MutableList<PageTextSegment>,
    ) {
        // 串行翻译保持 DOM 顺序并限制同时占用的原生推理任务数量。
        if (!isCurrent(tabId, generation) || tabId !in enabledTabs) return
        if (index >= extracted.segments.size) {
            apply(tabId, webView, generation, extracted, translated)
            return
        }
        val segment = extracted.segments[index]
        val core = TranslationTextPolicy.translatableCore(segment.text)
        engine.translate(core) { result ->
            if (!isCurrent(tabId, generation) || tabId !in enabledTabs) return@translate
            result.fold(
                onSuccess = { text ->
                    translated += segment.copy(
                        text = TranslationTextPolicy.restoreBoundaryWhitespace(segment.text, text),
                    )
                    translateNext(tabId, webView, generation, extracted, index + 1, translated)
                },
                onFailure = { fail(tabId, Failure.TRANSLATION) },
            )
        }
    }

    private fun apply(
        tabId: String,
        webView: WebView,
        generation: Long,
        extracted: ExtractedPageText,
        translated: List<PageTextSegment>,
    ) {
        // 脚本会逐项核对提取时原文；过期节点计为 stale，不覆盖网站刚写入的新内容。
        webView.evaluateJavascript(PageTranslationScriptFactory.apply(translated)) { raw ->
            if (!isCurrent(tabId, generation) || tabId !in enabledTabs) return@evaluateJavascript
            val result = PageTranslationDomResultCodec.decodeApplyResult(raw)
                ?: return@evaluateJavascript fail(tabId, Failure.PAGE_CHANGED)
            if (result.appliedCount > 0) {
                translatedTabs += tabId
                listener.onCompleted(tabId, result.appliedCount, extracted.truncated)
            }
            updateState(tabId, State.MONITORING)
        }
    }

    private fun fail(tabId: String, failure: Failure) {
        // 模型不可用时关闭开关；页面级失败保留监控态，后续 DOM 变化仍可重新尝试。
        if (failure == Failure.MODEL_PREPARATION) {
            enabledTabs.remove(tabId)
            translatedTabs.remove(tabId)
        }
        updateState(
            tabId,
            if (tabId in enabledTabs && preparedSourceLanguageTag != null) State.MONITORING else State.IDLE,
        )
        listener.onFailure(tabId, failure)
    }

    private fun updateState(tabId: String, state: State) {
        if (states[tabId] == state) return
        states[tabId] = state
        listener.onStateChanged(tabId, state)
    }

    private fun nextGeneration(tabId: String): Long = (generations[tabId] ?: 0L).plus(1L).also {
        generations[tabId] = it
    }

    private fun isCurrent(tabId: String, generation: Long): Boolean =
        !closed && generations[tabId] == generation
}
