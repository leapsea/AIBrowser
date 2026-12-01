package com.leapsea.aibrowser.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BrowserActivityAddressSearchContractTest {
    @Test
    fun `address search delegates selection and returns before navigation when no engine exists`() {
        // 搜索选择的行为由纯 Kotlin 单测覆盖；Activity 契约只锁定副作边界。
        val source = browserActivitySource().substringAfter("private fun executeSearch(query: String)")
            .substringBefore("private fun refreshAddressBarAction")
        val delegatedTarget = source.indexOf("searchCoordinator.targetForCurrentSearch(query)")
        val unavailableToast = source.indexOf("toast(getString(R.string.browser_search_engine_unavailable))")
        val unavailableReturn = source.indexOf("return", unavailableToast)
        val loadUrl = source.indexOf("tabManager.activeTab()?.webView?.loadUrl(target)", unavailableReturn)

        assertTrue(delegatedTarget >= 0)
        // 协调器返回 null 后必须在 loadUrl 前提示并返回。
        assertTrue(unavailableToast > delegatedTarget && unavailableReturn > unavailableToast && loadUrl > unavailableReturn)
        // Activity 不再越过协调器读取搜索仓储或复制默认引擎规则。
        assertFalse(source.contains("searchEngineRepository") || source.contains("SearchEngineSelectionPolicy"))
    }

    @Test
    fun `selected webpage text adds scoped search and translation actions`() {
        val source = browserActivitySource()

        assertTrue(source.contains("override fun onActionModeStarted(mode: ActionMode)"))
        assertTrue(source.contains("selectionActions.onActionModeStarted(mode)"))
        // 选区菜单的追加、读取与搜索已拆入 WebSelectionActionsController。
        val selection = File(
            browserActivityPath().replace("BrowserActivity.kt", "WebSelectionActionsController.kt"),
        ).readText()
        assertTrue(selection.contains("searchSelectedText(tab, text)"))
        assertTrue(selection.contains("searchCoordinator.targetForDefaultSearch(selectedText)"))
        assertTrue(selection.contains("tabManager.createTabInGroup(sourceTab.groupId, targetUrl)"))
        assertTrue(selection.contains("translateSelectedText(tab, text)"))
        assertTrue(source.contains("translateSelectedText = translation::translateSelectedText"))
        // 选区翻译的语种识别与模型检查已拆入 PageTranslationController。
        val translationController = File(
            browserActivityPath().replace("BrowserActivity.kt", "PageTranslationController.kt"),
        ).readText()
        assertTrue(translationController.contains("fun translateSelectedText(sourceTab: BrowserTabSession, selectedText: String)"))
        assertTrue(translationController.contains("resolvedSourceLanguageTag(sourceTab.id)"))
        assertTrue(translationController.contains("TranslationModelRequirementPolicy.missingLanguageTags"))
        assertTrue(translationController.contains("SettingsActivity.translationSettingsIntent(activity, sourceLanguageTag)"))
    }

    private fun browserActivitySource(): String = File(browserActivityPath()).readText()

    private fun browserActivityPath(): String {
        // Gradle 可从 module 或仓库根执行，两个候选保证该契约不会依赖当前工作目录。
        val candidates = listOf(
            File("src/main/java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt"),
            File("app/src/main/java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt"),
        )
        // 找不到源码应直接失败，不能让空字符串把 index 检查伪装成普通断言失败。
        return candidates.firstOrNull(File::isFile)?.path
            ?: error("Could not locate BrowserActivity source from ${File(".").absolutePath}")
    }
}
