package com.leapsea.aibrowser.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 锁定模型所有权、设置入口和当前 Tab 自动翻译边界。
 *
 * 这里验证跨文件静态合同，避免 UI 重排把开关放回主工具栏，或把模型 URL 交给文件下载器。
 * WebView/ML Kit 的真实异步行为仍由 Release 真机验收负责，JVM 测试不伪造平台实现。
 */
class TranslationArchitectureContractTest {
    @Test
    fun `settings exposes language network condition and model lifecycle`() {
        // 偏好控件与三个动态容器共同表达模型生命周期，列表行不在页面 XML 中写死。
        val layout = resource("res/layout/settings_section_translation.xml").readText()
        val item = resource("res/layout/item_translation_model.xml").readText()

        assertTrue(layout.contains("android:id=\"@+id/settings_section_translation\""))
        assertTrue(layout.contains("android:id=\"@+id/translation_source_language_value\""))
        assertTrue(layout.contains("android:id=\"@+id/translation_target_language_row\""))
        assertTrue(layout.contains("android:id=\"@+id/translation_required_models_group\""))
        assertTrue(layout.contains("android:id=\"@+id/translation_required_models_container\""))
        assertTrue(layout.contains("android:id=\"@+id/translation_model_wifi_only_switch\""))
        assertTrue(layout.contains("android:id=\"@+id/translation_model_downloaded_container\""))
        assertTrue(layout.contains("android:id=\"@+id/translation_model_downloading_container\""))
        assertTrue(layout.contains("android:id=\"@+id/translation_model_waiting_container\""))
        assertTrue(item.contains("android:id=\"@+id/translation_model_action\""))
        assertTrue(item.contains("android:id=\"@+id/translation_model_role\""))
    }

    @Test
    fun `ml kit owns model download instead of browser downloader`() {
        // 负向断言防止未来为了进度展示而绕开 SDK 私有模型协议。
        val manager = resource(
            "java/com/leapsea/aibrowser/data/translation/MlKitTranslationModelManager.kt",
        ).readText()

        assertTrue(manager.contains("RemoteModelManager"))
        assertTrue(manager.contains("manager.download(model, conditions)"))
        assertFalse(manager.contains("PersistentDownload"))
        assertFalse(manager.contains("HttpUrlConnection"))
    }

    @Test
    fun `translation process is bound only by explicit translation operations`() {
        val activity = resource("java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt").readText()
        // 翻译协调器的持有与懒创建已从 BrowserActivity 拆入 PageTranslationController。
        val translationController = resource("java/com/leapsea/aibrowser/ui/browser/PageTranslationController.kt").readText()
        val settings = resource("java/com/leapsea/aibrowser/ui/settings/SettingsActivity.kt").readText()
        val appGraph = resource("java/com/leapsea/aibrowser/AppGraph.kt").readText()
        val client = resource(
            "java/com/leapsea/aibrowser/data/translation/TranslationProcessClients.kt",
        ).readText()
        val catalog = resource(
            "java/com/leapsea/aibrowser/data/translation/BundledTranslationLanguageCatalog.kt",
        ).readText()

        assertTrue(translationController.contains("private var pageTranslationCoordinator: PageTranslationCoordinator? = null"))
        assertFalse(activity.substringAfter("override fun onCreate").substringBefore("override fun onNewIntent")
            .contains("createPageTranslationCoordinator"))
        // onCreate 只调用 start()，start 只记录设置快照，不能借此创建协调器。
        assertFalse(translationController.substringAfter("fun start()").substringBefore("fun resolvedSourceLanguageTag")
            .contains("createPageTranslationCoordinator"))
        // 翻译分区已拆到独立绑定器；渲染只投影协调器快照，不直接查询 SDK。
        val translationSection = resource("java/com/leapsea/aibrowser/ui/settings/TranslationSettingsSection.kt").readText()
        assertFalse(translationSection.substringAfter("fun render()")
            .substringBefore("private fun saveTranslationWifiOnly").contains("isDownloaded"))
        // 进入翻译分类页才刷新 SDK 模型清单，且每次进入只刷新一次。
        val sectionPage = resource("java/com/leapsea/aibrowser/ui/settings/SettingsSectionActivity.kt").readText()
        assertTrue(sectionPage.contains("viewModel.consumeTranslationRefresh()"))
        assertTrue(sectionPage.contains("translationModelManagementCoordinator.refresh()"))
        assertFalse(settings.contains("translationModelManagementCoordinator"))
        assertTrue(appGraph.contains("ProcessTranslationModelManager"))
        assertTrue(appGraph.contains("ProcessPageLanguageIdentifier"))
        assertTrue(appGraph.contains("ProcessTextTranslationEngine"))
        assertFalse(appGraph.contains("MlKitTranslationLanguageCatalog"))
        assertTrue(client.contains("appContext.bindService"))
        assertTrue(client.contains("第一条用户触发"))
        assertFalse(catalog.contains("com.google.mlkit"))
        assertTrue(catalog.contains("Translate 17.0.3"))
    }

    @Test
    fun `missing model opens translation settings instead of downloading implicitly`() {
        // 首次安装路径必须先给提示并离开浏览页，不能复用旧的页内下载确认框。
        // 翻译开关流程已从 BrowserActivity 拆入 PageTranslationController。
        val activity = resource("java/com/leapsea/aibrowser/ui/browser/PageTranslationController.kt").readText()
        val settings = resource("java/com/leapsea/aibrowser/ui/settings/SettingsActivity.kt").readText()
        val toggleFlow = activity.substringAfter("fun onTranslationToggleChanged")
            .substringBefore("private fun enableTranslationFor")

        assertTrue(toggleFlow.contains("translationModelManager.downloadedLanguageTags"))
        assertTrue(toggleFlow.contains("browser_translation_models_missing"))
        assertTrue(toggleFlow.contains("SettingsActivity.translationSettingsIntent(activity, sourceLanguageTag)"))
        assertFalse(toggleFlow.contains("translationModelManager.download("))
        // 缺模型时直接打开翻译分类页。
        assertTrue(settings.contains("SettingsSectionActivity.intent(context, SettingsSection.TRANSLATION, sourceLanguageTag)"))
    }

    @Test
    fun `translation settings highlights only models needed by current page`() {
        val settings = resource("java/com/leapsea/aibrowser/ui/settings/TranslationSettingsSection.kt").readText()
        val requiredFlow = settings.substringAfter("private fun renderTranslationRequiredModels")
            .substringBefore("/** 按已下载、下载中、等待下载三个互斥集合重建列表")

        assertTrue(requiredFlow.contains("TranslationModelRequirementPolicy.missingLanguageTags"))
        assertTrue(requiredFlow.contains("translationRequiredModelsGroup.visibility"))
        assertTrue(requiredFlow.contains("listOf(sourceLanguageTag, settings.targetLanguageTag).distinct()"))
        assertTrue(requiredFlow.contains("createTranslationModelRow"))
    }

    @Test
    fun `page language is detected on demand and passed to the translation process`() {
        // 语种识别已从 BrowserActivity 拆入 PageTranslationController。
        val activity = resource("java/com/leapsea/aibrowser/ui/browser/PageTranslationController.kt").readText()
        val script = resource(
            "java/com/leapsea/aibrowser/ui/translation/PageTranslationScriptFactory.kt",
        ).readText()
        val aidl = resource("aidl/com/leapsea/aibrowser/translation/ITranslationProcessService.aidl")
            .readText()
        val service = resource("java/com/leapsea/aibrowser/service/TranslationProcessService.kt").readText()

        // 页面 lang 优先、可见文本兜底；源和目标标签都必须跨进程进入 Translator。
        // 这些静态合同同时防止未来为了简化调用而重新硬编码英语源语言。
        assertTrue(activity.contains("PageTranslationScriptFactory.languageProbe()"))
        assertTrue(activity.contains("pageLanguageIdentifier.identify"))
        assertTrue(script.contains("document.documentElement.lang"))
        assertTrue(aidl.contains("identifyLanguage(String text"))
        assertTrue(aidl.contains("String sourceLanguageTag, String targetLanguageTag"))
        assertTrue(service.contains("MlKitTextTranslationEngine(sourceTag, targetTag)"))
    }

    @Test
    fun `automatic translation is gated by active tab and dynamic mutations`() {
        // Activity 负责可见性门，Coordinator 负责 generation，脚本只负责 DOM 变更标记。
        val activity = resource("java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt").readText()
        // 可见性门的实现位于 PageTranslationController，Activity 只在 Tab 切换时转发。
        val translationController = resource("java/com/leapsea/aibrowser/ui/browser/PageTranslationController.kt").readText()
        val coordinator = resource(
            "java/com/leapsea/aibrowser/ui/translation/PageTranslationCoordinator.kt",
        ).readText()
        val script = resource(
            "java/com/leapsea/aibrowser/ui/translation/PageTranslationScriptFactory.kt",
        ).readText()

        assertTrue(activity.contains("translation.onActiveTabChanged(tab.id)"))
        assertTrue(translationController.contains("pageTranslationCoordinator?.onActiveTabChanged(tabId)"))
        assertTrue(translationController.contains("tabManager.activeTab()?.takeIf"))
        assertTrue(coordinator.contains("enabledTabs.filterNot { it == activeTabId }"))
        assertTrue(coordinator.contains("nextGeneration(tabId)"))
        assertTrue(coordinator.contains("updateState(tabId, State.IDLE)"))
        assertTrue(script.contains("new MutationObserver"))
        assertTrue(script.contains("state.dirty"))
    }

    private fun resource(path: String): File =
        listOf(File("src/main/$path"), File("app/src/main/$path")).firstOrNull(File::isFile)
            ?: error("Missing resource: $path")
}
