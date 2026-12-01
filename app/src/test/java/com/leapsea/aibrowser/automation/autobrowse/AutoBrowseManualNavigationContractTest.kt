package com.leapsea.aibrowser.automation.autobrowse

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 自动浏览手动导航契约测试。
 *
 * 通过读取源文件片段验证关键调用路径是否保留，避免重构期间无意删改
 * 例如“用户手动选题后禁用继承自动回复”等行为约束。
 */
class AutoBrowseManualNavigationContractTest {
    @Test
    /**
     * 验证 BrowserActivity 暴露的历史回调是否持续传递当前 URL 与 tab。
     */
    fun `browser forwards SPA history changes to auto browse engine`() {
        // WebViewClient 回调已从 BrowserActivity 拆入 BrowserWebViewFactory。
        val browser = source("java/com/leapsea/aibrowser/ui/browser/BrowserWebViewFactory.kt")
        val historyCallback = browser.substringAfter("override fun doUpdateVisitedHistory")
            .substringBefore("override fun shouldInterceptRequest")

        assertTrue(historyCallback.contains("autoBrowseEngine.onPageLocationChanged(tabId, view, url)"))
    }

    @Test
    /**
     * 手选主题只能启动手选链路，不能复用自动主题的回复权限。
     */
    fun `user selected topic rebinds state and cannot inherit automatic reply`() {
        val engine = source("java/com/leapsea/aibrowser/automation/autobrowse/SiteAutoBrowseEngine.kt")
        val binding = engine.substringAfter("private fun bindObservedTopic")
            .substringBefore("private fun requeueInterruptedTopic")
        val reply = engine.substringAfter("private fun processRedEnvelopeReply")
            .substringBefore("private fun postRedEnvelopeReply")

        assertTrue(binding.contains("requeueInterruptedTopic(previous)"))
        assertTrue(binding.contains("removeQueuedTopic(observation.topicId)"))
        assertTrue(binding.contains("currentTopicUserSelected = true"))
        assertTrue(binding.contains("currentTopicGeneration += 1"))
        assertTrue(reply.contains("if (currentTopicUserSelected) return continuation()"))
        assertTrue(reply.contains("canContinueRedEnvelopeReply(topic.id, generation)"))
        assertTrue(reply.contains("topicReplyHistory.tryBegin(topic.url)"))
    }

    @Test
    fun `red envelope reply posts in current page context without clicking composer`() {
        val engine = source("java/com/leapsea/aibrowser/automation/autobrowse/SiteAutoBrowseEngine.kt")
        val submit = engine.substringAfter("private fun postRedEnvelopeReply")
            .substringBefore("private fun buildRedEnvelopeInspectionScript")

        // 自动回复必须走同源脚本工厂，并在真实 HTTP 成功后才增加计数。
        assertTrue(submit.contains("RedEnvelopePostScriptFactory.start"))
        assertTrue(submit.contains("RedEnvelopePostScriptFactory.poll"))
        assertTrue(submit.contains("if (result.success)"))
        assertTrue(submit.contains("topicReplyHistory.markReplied(topicUrl)"))
        assertTrue(submit.contains("topicReplyHistory.markFailed(topicUrl)"))
        assertTrue(!submit.contains("button.click()"))
        assertTrue(!submit.contains("editor.dispatchEvent"))
    }

    @Test
    /**
     * 阅读和结束分支互斥，防止同一主题在结束时再次触发读取动作。
     */
    fun `reading recommendation extraction and reply start together while deadline switches topic`() {
        val engine = source("java/com/leapsea/aibrowser/automation/autobrowse/SiteAutoBrowseEngine.kt")
        val beginReading = engine.substringAfter("private fun beginReadingTopic")
            .substringBefore("private fun scrollOnce")
        val finishTopic = engine.substringAfter("private fun finishCurrentTopic")
            .substringBefore("private fun isCurrentTopicGeneration")

        assertTrue(beginReading.contains("readingPacingPolicy.topicReadingWindowMs"))
        assertTrue(beginReading.contains("coordinator.beginTopicReading("))
        assertTrue(beginReading.contains("dwellTimeMs = readingWindowMs"))
        assertTrue(beginReading.contains("discoverAndAppendRelatedTopics(generation) {}"))
        assertTrue(beginReading.contains("processRedEnvelopeReply(generation) {}"))
        assertTrue(beginReading.contains("handler.postDelayed(::finishCurrentTopic"))
        assertTrue(finishTopic.contains("currentTopicGeneration += 1"))
        assertTrue(finishTopic.contains("completeCurrentTopic()"))
        assertTrue(!finishTopic.contains("discoverAndAppendRelatedTopics"))
        assertTrue(!finishTopic.contains("processRedEnvelopeReply"))
    }

    @Test
    /**
     * 用户切换到其他 Tab 后，定时滚动仍必须通过任务 tabId 解析原 WebView。
     */
    fun `scheduled scroll remains bound to automation task tab`() {
        val engine = source("java/com/leapsea/aibrowser/automation/autobrowse/SiteAutoBrowseEngine.kt")
        val binding = engine.substringAfter("private fun taskTabWebView")
            .substringBefore("private fun extractAndRankTopics")
        val scrolling = engine.substringAfter("private fun scrollOnce")
            .substringBefore("private fun scheduleNextScroll")
        val browser = source("java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt")

        assertTrue(binding.contains("taskTabWebViewProvider(taskTabId)"))
        assertTrue(binding.contains("takeIf { it === boundWebView }"))
        assertTrue(scrolling.contains("val view = taskTabWebView() ?: return"))
        assertTrue(!scrolling.contains("activeTab()"))
        assertTrue(browser.contains("taskTabWebViewProvider = { taskTabId -> tabManager.findTab(taskTabId)?.webViewOrNull }"))
    }

    private fun source(relative: String): String = listOf(
        File("app/src/main/$relative"),
        File("src/main/$relative"),
    ).firstOrNull(File::isFile)?.readText() ?: error("Missing $relative")
}
