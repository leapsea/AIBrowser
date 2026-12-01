package com.leapsea.aibrowser.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 校验翻译入口在浏览器更多菜单中的约束布局与接口契约。
 */
class BrowserTranslationLayoutContractTest {
    @Test
    /**
     * 校验布局新增切换控件存在且入口文案不再依赖旧按钮。
     */
    fun `translation entry is a tab scoped toggle in more tools`() {
        val layout = resource("res/layout/activity_browser.xml").readText()
        val catalog = resource("res/raw/more_toolbar_catalog.json").readText()

        assertTrue(!layout.contains("android:id=\"@+id/translate_button\""))
        assertTrue(catalog.contains("\"viewIdResource\": \"more_translation_toggle\""))
        assertTrue(catalog.contains("\"id\": \"translation\""))
        assertTrue(catalog.contains("\"kind\": \"toggle\""))
        assertTrue(!layout.contains("android:id=\"@+id/translation_attribution\""))
        assertTrue(!layout.contains("android:text=\"@string/browser_translation_attribution\""))
    }

    @Test
    /**
     * 校验翻译流程不通过 WebView JS bridge 注入，遵循本地 MLKit 运行时语义。
     */
    fun `translation integration has no JavaScript bridge or Chrome API key`() {
        val activity = resource("java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt").readText()
        // 翻译轮询已从 BrowserActivity 拆入 PageTranslationController，两处都不得出现 JS bridge。
        val translationController = resource("java/com/leapsea/aibrowser/ui/browser/PageTranslationController.kt").readText()
        val engine = resource("java/com/leapsea/aibrowser/data/translation/MlKitEnglishChineseTranslationEngine.kt").readText()
        // WebView 构造已拆入 BrowserWebViewFactory，JS bridge 禁令同样覆盖工厂。
        val webViewFactory = resource("java/com/leapsea/aibrowser/ui/browser/BrowserWebViewFactory.kt").readText()

        assertTrue(!activity.contains("addJavascriptInterface"))
        assertTrue(!activity.contains("x-goog-api-key"))
        assertTrue(!webViewFactory.contains("addJavascriptInterface"))
        assertTrue(!webViewFactory.contains("x-goog-api-key"))
        assertTrue(!translationController.contains("addJavascriptInterface"))
        assertTrue(!translationController.contains("x-goog-api-key"))
        // 源语种来自网页识别结果，不能重新退化为固定英语。
        assertTrue(engine.contains("TranslateLanguage.fromLanguageTag(sourceLanguageTag)"))
        assertTrue(!engine.contains("TranslateLanguage.ENGLISH"))
        assertTrue(engine.contains("targetLanguageTag"))
        assertTrue(translationController.contains("val translation = pageTranslationCoordinator ?: return"))
        assertTrue(translationController.contains("takeIf { translation.isEnabled(it.id) }"))
        assertTrue(translationController.contains("tabManager.activeTab()?.takeIf"))
    }

    private fun resource(path: String): File =
        listOf(File("src/main/$path"), File("app/src/main/$path")).firstOrNull(File::isFile)
            ?: error("Missing resource: $path")
}
