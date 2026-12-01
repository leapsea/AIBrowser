package com.leapsea.aibrowser.ui.browser

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.ComponentActivity
import com.leapsea.aibrowser.AppGraph
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.domain.translation.PageLanguageResolutionPolicy
import com.leapsea.aibrowser.domain.translation.TranslationModelRequirementPolicy
import com.leapsea.aibrowser.domain.translation.TranslationSettings
import com.leapsea.aibrowser.ui.moremenu.MoreMenuButton
import com.leapsea.aibrowser.ui.settings.SettingsActivity
import com.leapsea.aibrowser.ui.tabs.BrowserTabSession
import com.leapsea.aibrowser.ui.tabs.TabSessionManager
import com.leapsea.aibrowser.ui.translation.PageTranslationCoordinator
import com.leapsea.aibrowser.ui.translation.PageTranslationDomResultCodec
import com.leapsea.aibrowser.ui.translation.PageTranslationScriptFactory
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 网页翻译在浏览页侧的唯一所有者：整页翻译开关、源语种识别与模型检查、动态内容轮询、
 * 目标语种变更后的统一复位，以及选中文字的一次性翻译。
 *
 * 从 BrowserActivity 拆出后，Activity 只在 Tab 关闭/WebView 释放、页面开始/地址变化/完成、
 * Tab 切换、前后台切换与数据恢复时调用本类；翻译协调器只在用户明确开启翻译时才创建，
 * 冷启动不会创建 Translator 或绑定翻译进程。所有 WebView 与 View 操作都在主线程执行，
 * 翻译进程的回调统一经 runOnUiThread 回到主线程后再校验 generation、Tab 与 URL 身份。
 *
 * @param sessionManager 返回已装配的 TabSessionManager；数据恢复等待页返回 null。
 * @param isInternalPage 判断内置首页，内置页不允许开启翻译。
 * @param translationToggle 返回更多菜单中的翻译开关；菜单尚未渲染时返回 null。
 * @param hideMoreMenu 用户操作翻译开关后收起更多菜单，让出页面供用户观察翻译进度。
 * @param launchSettings 以浏览页的设置启动器打开翻译设置，返回结果仍由 Activity 统一处理。
 */
internal class PageTranslationController(
    private val activity: ComponentActivity,
    private val graph: AppGraph,
    private val sessionManager: () -> TabSessionManager?,
    private val isInternalPage: (String) -> Boolean,
    private val translationToggle: () -> MoreMenuButton?,
    private val hideMoreMenu: () -> Unit,
    private val launchSettings: (Intent) -> Unit,
) {
    // 未触发翻译时保持 null；不能因 BrowserActivity 冷启动创建 Translator 或绑定翻译进程。
    private var pageTranslationCoordinator: PageTranslationCoordinator? = null
    private var translationUiAlive = false
    private var appliedTranslationSettings: TranslationSettings? = null
    // 程序投影开关状态时置位，阻止监听器把投影误当作用户操作。
    private var bindingTranslationToggle = false
    // 用户取消、导航和新的识别请求都会递增；旧的 WebView/IPC 回调即使 URL 相同也会失效。
    private var translationPreparationGeneration = 0L
    // 完成提示以 Tab 为单位去重，动态内容的后续批次不重复打断浏览。
    private val translationCompletionAnnouncedTabs = linkedSetOf<String>()
    // Handler 只在 Activity 前台存活，不把 DOM 监控扩大成后台轮询任务。
    private val translationMonitorHandler = Handler(Looper.getMainLooper())
    private var translationMonitoringActive = false
    /** 只轮询当前可见且已开启的 Tab；后台 Tab 不会产生 evaluateJavascript 或 ML Kit 调用。 */
    private val translationMonitorRunnable = object : Runnable {
        override fun run() {
            if (!translationMonitoringActive || !translationUiAlive) return
            val translation = pageTranslationCoordinator ?: return
            val tabManager = sessionManager() ?: return
            tabManager.activeTab()?.takeIf { translation.isEnabled(it.id) }?.let { tab ->
                translation.pollDynamicContent(tab.id, tab.webView)
            }
            if (translation.hasEnabledTabs()) {
                translationMonitorHandler.postDelayed(this, TRANSLATION_DYNAMIC_POLL_INTERVAL_MS)
            }
        }
    }

    /** 浏览器完成装配时调用：打开 UI 投影门并记录当前翻译设置快照，但不创建协调器。 */
    fun start() {
        translationUiAlive = true
        appliedTranslationSettings = graph.translationSettingsRepository.load()
    }

    /** 当前文档已确认的源语种；设置页据此标注需要的源模型，未开启翻译时返回 null。 */
    fun resolvedSourceLanguageTag(tabId: String?): String? =
        pageTranslationCoordinator?.resolvedSourceLanguageTag(tabId)

    /** Tab 关闭时撤销该 Tab 的翻译状态与完成提示记录。 */
    fun onTabClosed(tabId: String) {
        // 关闭后可能已无开启的 Tab，需要重新评估是否继续轮询。
        pageTranslationCoordinator?.onTabClosed(tabId)
        scheduleTranslationMonitoringIfNeeded()
        translationCompletionAnnouncedTabs.remove(tabId)
    }

    /** LRU 回收或渲染器恢复释放 WebView 时，协调器不能继续持有旧实例。 */
    fun onWebViewReleased(tabId: String) {
        pageTranslationCoordinator?.onWebViewReleased(tabId)
        scheduleTranslationMonitoringIfNeeded()
        translationCompletionAnnouncedTabs.remove(tabId)
    }

    /** 新文档开始加载：作废所有在途的识别与模型检查，并清除上一文档的源语种结论。 */
    fun onPageStarted(tabId: String) {
        translationPreparationGeneration++
        pageTranslationCoordinator?.onPageStarted(tabId)
        translationCompletionAnnouncedTabs.remove(tabId)
    }

    /** SPA 路由变化等同新文档：已开启的 Tab 在旧译文恢复后重新识别语种。 */
    fun onPageLocationChanged(tabId: String, webView: WebView, active: Boolean) {
        translationCompletionAnnouncedTabs.remove(tabId)
        pageTranslationCoordinator?.onPageLocationChanged(
            tabId = tabId,
            webView = webView,
            active = active,
            onRestored = {
                prepareEnabledTranslationForPage(tabId, webView, announceNoText = false)
            },
        )
    }

    /** 当前 Tab 的页面加载完成后，若该 Tab 已开启翻译则重新准备并提示无可译文本。 */
    fun onPageFinished(tabId: String, webView: WebView) {
        prepareEnabledTranslationForPage(tabId, webView, announceNoText = true)
    }

    /** Tab 切换的第一步：先作废上一 Tab 的在途回调，再由 [onTabActivated] 决定是否续译。 */
    fun onActiveTabChanged(tabId: String) {
        pageTranslationCoordinator?.onActiveTabChanged(tabId)
    }

    /** 只有此处的当前 Tab 会恢复 IDLE/MONITORING 翻译流水线。 */
    fun onTabActivated(tab: BrowserTabSession) {
        val translation = pageTranslationCoordinator
        if (translation?.hasResolvedSourceLanguage(tab.id) == true) {
            translation.onTabActivated(tab.id, tab.webView)
        } else if (translation?.isEnabled(tab.id) == true) {
            prepareEnabledTranslationForPage(tab.id, tab.webView, announceNoText = false)
        }
    }

    /** 前台恢复：先处理设置页可能发生的语种变更，再恢复当前 Tab 的轮询。 */
    fun resume() {
        refreshTranslationSettings()
        translationMonitoringActive = true
        scheduleTranslationMonitoringIfNeeded()
    }

    /** WebView 状态留在内存，但 Activity 不可见时停止所有动态内容探测。 */
    fun pause() {
        translationMonitoringActive = false
        translationMonitorHandler.removeCallbacks(translationMonitorRunnable)
    }

    /** 数据恢复会销毁全部 WebView：先停止轮询并关闭翻译器，防止其持有旧 WebView。 */
    fun release() {
        translationMonitoringActive = false
        translationMonitorHandler.removeCallbacks(translationMonitorRunnable)
        pageTranslationCoordinator?.close()
        pageTranslationCoordinator = null
    }

    /** Activity 销毁：关闭投影门后再释放，排队中的翻译回调不会触碰销毁中的窗口。 */
    fun destroy() {
        translationUiAlive = false
        release()
    }

    /** 更多工具的开关只读写当前 tabId；异步模型检查完成前会再次校验 Tab 和 WebView 身份。 */
    fun onTranslationToggleChanged(enabled: Boolean) {
        if (bindingTranslationToggle) return
        val tab = sessionManager()?.activeTab() ?: return
        val url = tab.webView.url ?: tab.url
        if (isInternalPage(url)) {
            toast(activity.getString(R.string.browser_translation_internal_page))
            renderTranslationUi()
            return
        }
        hideMoreMenu()
        if (!enabled) {
            translationPreparationGeneration++
            // 关闭开关同时恢复该 Tab 中仍由翻译器持有的文本节点。
            translationCompletionAnnouncedTabs.remove(tab.id)
            pageTranslationCoordinator?.setEnabled(
                tab.id,
                tab.webView,
                enabled = false,
            )
            scheduleTranslationMonitoringIfNeeded()
            renderTranslationUi()
            return
        }

        prepareTranslationForPage(tab.id, tab.webView, enableAfterCheck = true, announceNoText = true)
    }

    /** 已开启的 Tab 每次真实导航或 SPA 路由变化后都重新识别，不能沿用上一页源语种。 */
    private fun prepareEnabledTranslationForPage(
        tabId: String,
        webView: WebView,
        announceNoText: Boolean,
    ) {
        if (pageTranslationCoordinator?.isEnabled(tabId) != true) return
        prepareTranslationForPage(tabId, webView, enableAfterCheck = false, announceNoText)
    }

    /** 识别网页语种并联合检查源、目标模型；任一步过期都不得触碰新页面。 */
    private fun prepareTranslationForPage(
        tabId: String,
        webView: WebView,
        enableAfterCheck: Boolean,
        announceNoText: Boolean,
    ) {
        // 捕获发起时的 generation 与 URL，任一异步阶段返回时都据此判定是否过期。
        val requestGeneration = ++translationPreparationGeneration
        val pageUrl = webView.url
        webView.evaluateJavascript(PageTranslationScriptFactory.languageProbe()) { raw ->
            if (!isCurrentTranslationPage(tabId, webView, pageUrl, requestGeneration)) {
                return@evaluateJavascript
            }
            val probe = PageTranslationDomResultCodec.decodeLanguageProbe(raw)
            if (probe == null) {
                handleTranslationLanguageFailure(tabId, webView)
                return@evaluateJavascript
            }
            val supportedTags = graph.translationLanguageCatalog.supportedLanguageTags().toSet()
            val declaredTag = PageLanguageResolutionPolicy.normalizeSupportedTag(
                probe.declaredLanguageTag,
                supportedTags,
            )
            // HTML 声明语种可信时直接检查模型，省去一次跨进程语言识别。
            if (declaredTag != null) {
                checkRequiredTranslationModels(
                    tabId,
                    webView,
                    pageUrl,
                    requestGeneration,
                    declaredTag,
                    enableAfterCheck,
                    announceNoText,
                )
                return@evaluateJavascript
            }
            graph.pageLanguageIdentifier.identify(probe.visibleTextSample) { result ->
                activity.runOnUiThread {
                    if (!isCurrentTranslationPage(tabId, webView, pageUrl, requestGeneration)) {
                        return@runOnUiThread
                    }
                    val identifiedTag = result.getOrNull()?.let {
                        PageLanguageResolutionPolicy.normalizeSupportedTag(it, supportedTags)
                    }
                    if (identifiedTag == null) {
                        handleTranslationLanguageFailure(tabId, webView)
                    } else {
                        checkRequiredTranslationModels(
                            tabId,
                            webView,
                            pageUrl,
                            requestGeneration,
                            identifiedTag,
                            enableAfterCheck,
                            announceNoText,
                        )
                    }
                }
            }
        }
    }

    /**
     * 源语种已确认后联合检查源、目标两个模型；缺失时关闭开关并跳转翻译设置，不在浏览页隐式下载。
     * 模型清单由独立翻译进程返回，回调回到主线程后再次核对页面身份。
     */
    private fun checkRequiredTranslationModels(
        tabId: String,
        webView: WebView,
        pageUrl: String?,
        requestGeneration: Long,
        sourceLanguageTag: String,
        enableAfterCheck: Boolean,
        announceNoText: Boolean,
    ) {
        val settings = graph.translationSettingsRepository.load()
        // 页面已是目标语种时没有可翻译内容，直接复位开关而不启动翻译进程。
        if (sourceLanguageTag == settings.targetLanguageTag) {
            disableTranslationAfterPreparationFailure(tabId, webView)
            toast(activity.getString(R.string.browser_translation_already_target_language))
            return
        }
        graph.translationModelManager.downloadedLanguageTags { result ->
            activity.runOnUiThread {
                if (!isCurrentTranslationPage(tabId, webView, pageUrl, requestGeneration)) {
                    return@runOnUiThread
                }
                result.fold(
                    onSuccess = { downloaded ->
                        val missing = TranslationModelRequirementPolicy.missingLanguageTags(
                            sourceLanguageTag,
                            settings.targetLanguageTag,
                            downloaded,
                        )
                        if (missing.isNotEmpty()) {
                            disableTranslationAfterPreparationFailure(tabId, webView)
                            val labels = missing.sorted().joinToString("、", transform = ::translationLanguageLabel)
                            toast(activity.getString(R.string.browser_translation_models_missing, labels))
                            launchSettings(
                                SettingsActivity.translationSettingsIntent(activity, sourceLanguageTag),
                            )
                        } else if (enableAfterCheck) {
                            enableTranslationFor(tabId, webView, sourceLanguageTag)
                        } else {
                            pageTranslationCoordinator?.onPageReady(
                                tabId,
                                webView,
                                sourceLanguageTag,
                                announceNoText,
                            )
                        }
                    },
                    onFailure = {
                        disableTranslationAfterPreparationFailure(tabId, webView)
                        toast(activity.getString(R.string.browser_translation_model_failed))
                    },
                )
            }
        }
    }

    /** 识别失败不猜测英语，直接关闭开关并提示用户。 */
    private fun handleTranslationLanguageFailure(tabId: String, webView: WebView) {
        disableTranslationAfterPreparationFailure(tabId, webView)
        toast(activity.getString(R.string.browser_translation_language_unresolved))
    }

    /** 准备失败时作废在途请求，并把已开启的 Tab 复位为关闭态。 */
    private fun disableTranslationAfterPreparationFailure(tabId: String, webView: WebView) {
        translationPreparationGeneration++
        if (pageTranslationCoordinator?.isEnabled(tabId) == true) {
            pageTranslationCoordinator?.setEnabled(tabId, webView, enabled = false)
        }
        scheduleTranslationMonitoringIfNeeded()
        renderTranslationUi()
    }

    /** generation、UI 存活、当前 Tab、WebView 实例与 URL 五项全部匹配才允许继续。 */
    private fun isCurrentTranslationPage(
        tabId: String,
        webView: WebView,
        pageUrl: String?,
        requestGeneration: Long,
    ): Boolean {
        val tabManager = sessionManager() ?: return false
        return translationPreparationGeneration == requestGeneration &&
            translationUiAlive && tabManager.activeTabId == tabId &&
            tabManager.findTab(tabId)?.webViewOrNull === webView && webView.url == pageUrl
    }

    private fun enableTranslationFor(tabId: String, webView: WebView, sourceLanguageTag: String) {
        // 每次重新开启都允许当前页面的首批结果提示一次。
        translationCompletionAnnouncedTabs.remove(tabId)
        requirePageTranslationCoordinator().setEnabled(
            tabId,
            webView,
            enabled = true,
            sourceLanguageTag = sourceLanguageTag,
        )
        scheduleTranslationMonitoringIfNeeded()
        renderTranslationUi()
    }

    private fun translationLanguageLabel(languageTag: String): String {
        // 语种名称跟随当前应用 Locale，底层识别仍使用稳定 BCP-47 标签。
        val displayLocale = activity.resources.configuration.locales[0]
        return Locale.forLanguageTag(languageTag).getDisplayName(displayLocale).ifBlank {
            languageTag.uppercase(Locale.ROOT)
        }
    }

    /** 把当前 Tab 的翻译状态投影到更多菜单开关；内置页禁用开关。 */
    fun renderTranslationUi() {
        val tabManager = sessionManager() ?: return
        val moreTranslationToggle = translationToggle() ?: return
        val tab = tabManager.activeTab()
        // UI 只投影当前 Tab；其他 Tab 的 enabled 不能让这个 Switch 保持选中。
        val internalPage = tab == null || isInternalPage(tab.webView.url ?: tab.url)
        val enabled = tab != null && pageTranslationCoordinator?.isEnabled(tab.id) == true
        bindingTranslationToggle = true
        moreTranslationToggle.isChecked = enabled
        bindingTranslationToggle = false
        moreTranslationToggle.isEnabled = !internalPage
        moreTranslationToggle.alpha = if (internalPage) 0.38f else 1f
        moreTranslationToggle.contentDescription = activity.getString(
            if (enabled) R.string.browser_translate_restore_action else R.string.browser_translate_action,
        )
    }

    /** 更换目标语种会关闭所有运行态 Tab 开关，防止同一页面混合两个目标语言的译文。 */
    private fun refreshTranslationSettings() {
        val latest = graph.translationSettingsRepository.load()
        val previous = appliedTranslationSettings
        appliedTranslationSettings = latest
        if (previous == null || previous.targetLanguageTag == latest.targetLanguageTag) {
            // 只改网络约束不影响已创建 Translator；未触发时此处只读取应用偏好。
            renderTranslationUi()
            return
        }
        val translation = pageTranslationCoordinator
        if (translation == null) {
            renderTranslationUi()
            return
        }
        // 先恢复所有仍存活的 WebView，再替换 Translator，避免页面遗留上一目标语种的译文。
        sessionManager()?.liveTabs()?.filter { translation.isEnabled(it.id) }?.forEach { tab ->
            // 恢复是异步的；generation 保证旧协调器的后续回调不再投影 UI。
            translation.setEnabled(
                tab.id,
                tab.webView,
                enabled = false,
            )
        }
        translation.close()
        pageTranslationCoordinator = null
        translationCompletionAnnouncedTabs.clear()
        scheduleTranslationMonitoringIfNeeded()
        renderTranslationUi()
    }

    /**
     * 协调器回调可能来自翻译进程线程；所有投影都切回主线程，并且后台 Tab 的状态不转化为当前页 Toast。
     */
    private fun createPageTranslationCoordinator(
        settings: TranslationSettings,
    ): PageTranslationCoordinator = PageTranslationCoordinator(
        // 单个 Coordinator 固定目标语种；当前网页源语种在每次导航后重新识别。
        engine = graph.createPageTranslationEngine(settings.targetLanguageTag),
        listener = object : PageTranslationCoordinator.Listener {
            override fun onStateChanged(tabId: String, state: PageTranslationCoordinator.State) {
                activity.runOnUiThread {
                    if (!translationUiAlive) return@runOnUiThread
                    renderTranslationUi()
                    // 后台 Tab 的状态投影不得变成当前页面的 Toast。
                    if (sessionManager()?.activeTabId != tabId) return@runOnUiThread
                    when (state) {
                        PageTranslationCoordinator.State.PREPARING_MODEL ->
                            toast(activity.getString(R.string.browser_translation_preparing))
                        PageTranslationCoordinator.State.TRANSLATING ->
                            if (tabId !in translationCompletionAnnouncedTabs) {
                                toast(activity.getString(R.string.browser_translation_running))
                            }
                        else -> Unit
                    }
                }
            }

            override fun onCompleted(tabId: String, translatedCount: Int, truncated: Boolean) {
                activity.runOnUiThread {
                    // 一个页面首批完成后即静默处理后续 MutationObserver 批次。
                    if (!translationUiAlive || sessionManager()?.activeTabId != tabId ||
                        !translationCompletionAnnouncedTabs.add(tabId)
                    ) return@runOnUiThread
                    toast(activity.getString(
                        if (truncated) R.string.browser_translation_complete_partial
                        else R.string.browser_translation_complete,
                        translatedCount,
                    ))
                }
            }

            override fun onNoTranslatableText(tabId: String) {
                activity.runOnUiThread {
                    if (translationUiAlive && sessionManager()?.activeTabId == tabId &&
                        translationCompletionAnnouncedTabs.add(tabId)
                    ) {
                        toast(activity.getString(R.string.browser_translation_no_text))
                    }
                }
            }

            override fun onFailure(tabId: String, failure: PageTranslationCoordinator.Failure) {
                activity.runOnUiThread {
                    if (!translationUiAlive || sessionManager()?.activeTabId != tabId) return@runOnUiThread
                    val message = when (failure) {
                        PageTranslationCoordinator.Failure.MODEL_PREPARATION ->
                            R.string.browser_translation_model_failed
                        PageTranslationCoordinator.Failure.PAGE_CHANGED ->
                            R.string.browser_translation_page_changed
                        PageTranslationCoordinator.Failure.RESTORE ->
                            R.string.browser_translation_restore_failed
                        else -> R.string.browser_translation_failed
                    }
                    toast(activity.getString(message))
                }
            }
        },
    )

    /** 仅由用户明确开启网页翻译的路径调用；普通浏览和页面导航不得触发创建。 */
    private fun requirePageTranslationCoordinator(): PageTranslationCoordinator {
        pageTranslationCoordinator?.let { return it }
        val settings = appliedTranslationSettings ?: graph.translationSettingsRepository.load().also {
            appliedTranslationSettings = it
        }
        return createPageTranslationCoordinator(settings).also { pageTranslationCoordinator = it }
    }

    /** 只有前台且存在已开启 Tab 时才排队下一次轮询；重复调用先移除旧任务，保证最多一个待执行。 */
    private fun scheduleTranslationMonitoringIfNeeded() {
        translationMonitorHandler.removeCallbacks(translationMonitorRunnable)
        if (translationMonitoringActive && pageTranslationCoordinator?.hasEnabledTabs() == true) {
            translationMonitorHandler.postDelayed(
                translationMonitorRunnable,
                TRANSLATION_DYNAMIC_POLL_INTERVAL_MS,
            )
        }
    }

    /**
     * 选中文字翻译沿用网页级语种识别与独立 ML Kit 模型，不把所选短句误当作网页语种。
     * 缺少模型时只跳转模型管理页，不创建普通下载任务。
     * 目标语种来自翻译设置快照，执行期间设置发生变化也不会混用两个 Translator。
     * 模型清单由独立翻译进程返回，下载管理器和普通下载数据库不参与模型生命周期。
     * 源语种等于目标语种时直接结束，避免无意义地启动翻译服务或改写选中文字。
     * 下载模型入口接收识别出的网页源语种，使设置页可以明确标注源模型与目标模型。
     * 所有异步结果回到主线程后再触碰 Toast、Activity 导航或对话框。
     * 识别失败不尝试猜测英语，避免在短句、代码和混合语言页面上产生错误结果。
     */
    fun translateSelectedText(sourceTab: BrowserTabSession, selectedText: String) {
        resolveSelectionPageLanguage(sourceTab) { sourceLanguageTag ->
            if (sourceLanguageTag == null) {
                toast(activity.getString(R.string.browser_translation_language_unresolved))
                return@resolveSelectionPageLanguage
            }
            val settings = graph.translationSettingsRepository.load()
            if (sourceLanguageTag == settings.targetLanguageTag) {
                toast(activity.getString(R.string.browser_translation_already_target_language))
                return@resolveSelectionPageLanguage
            }
            graph.translationModelManager.downloadedLanguageTags { result ->
                activity.runOnUiThread {
                    val downloaded = result.getOrElse {
                        toast(activity.getString(R.string.browser_translation_model_failed))
                        return@runOnUiThread
                    }
                    val missing = TranslationModelRequirementPolicy.missingLanguageTags(
                        sourceLanguageTag,
                        settings.targetLanguageTag,
                        downloaded,
                    )
                    if (missing.isNotEmpty()) {
                        val labels = missing.sorted().joinToString("、", transform = ::translationLanguageLabel)
                        toast(activity.getString(R.string.browser_translation_models_missing, labels))
                        launchSettings(SettingsActivity.translationSettingsIntent(activity, sourceLanguageTag))
                        return@runOnUiThread
                    }
                    runSelectedTextTranslation(sourceLanguageTag, settings, selectedText)
                }
            }
        }
    }

    /**
     * 优先复用当前文档已经确认的源语种，避免再次扫描同一页面可见文本。
     * Coordinator 会在真实导航开始时清除旧值，因此复用不会跨文档继承语言结论。
     * 未开启整页翻译时使用与整页功能相同的声明语言、可见文本样本和支持语种集合。
     * HTML 声明只有在 ML Kit 支持列表中才可信，地区标签会经统一策略归一化。
     * 没有有效声明时才调用本地语言识别器，短选区本身不进入识别输入。
     * 页面 URL 或 WebView 实例变化会返回 null，迟到结果不能作用于替换后的 Tab。
     * 回调只返回稳定 BCP-47 标签，不向调用方暴露页面采样文本。
     */
    private fun resolveSelectionPageLanguage(
        sourceTab: BrowserTabSession,
        callback: (String?) -> Unit,
    ) {
        pageTranslationCoordinator?.resolvedSourceLanguageTag(sourceTab.id)?.let {
            callback(it)
            return
        }
        val pageUrl = sourceTab.webView.url
        sourceTab.webView.evaluateJavascript(PageTranslationScriptFactory.languageProbe()) { raw ->
            if (sessionManager()?.findTab(sourceTab.id)?.webViewOrNull !== sourceTab.webView || sourceTab.webView.url != pageUrl) {
                callback(null)
                return@evaluateJavascript
            }
            val probe = PageTranslationDomResultCodec.decodeLanguageProbe(raw)
            if (probe == null) {
                callback(null)
                return@evaluateJavascript
            }
            val supportedTags = graph.translationLanguageCatalog.supportedLanguageTags().toSet()
            val declaredTag = PageLanguageResolutionPolicy.normalizeSupportedTag(
                probe.declaredLanguageTag,
                supportedTags,
            )
            if (declaredTag != null) {
                callback(declaredTag)
                return@evaluateJavascript
            }
            graph.pageLanguageIdentifier.identify(probe.visibleTextSample) { result ->
                activity.runOnUiThread {
                    callback(
                        result.getOrNull()?.let {
                            PageLanguageResolutionPolicy.normalizeSupportedTag(it, supportedTags)
                        },
                    )
                }
            }
        }
    }

    /**
     * 单次选区翻译创建独立客户端，完成、失败或用户取消后都关闭远端 Translator。
     * 进度对话框仅承载当前请求，不保存在字段中，Activity 重建不会静默重放文本。
     * AtomicBoolean 同时覆盖 UI 取消和跨进程回调，防止关闭后的结果重新弹出窗口。
     * prepare 只使用已下载模型；模型缺失已在上层处理，这里不触发任何下载行为。
     * Translator 回调线程不固定，所有视觉反馈统一切回 Activity 主线程。
     * 成功路径先移除 dismiss 监听再关闭引擎，避免正常关闭被误标成用户取消。
     * 失败路径由 dismiss 监听兜底关闭引擎，不让翻译进程保留无主 clientId。
     * 原文只作为本次方法参数存在，不进入任务快照、日志或下载授权结构。
     */
    private fun runSelectedTextTranslation(
        sourceLanguageTag: String,
        settings: TranslationSettings,
        selectedText: String,
    ) {
        // 选区翻译使用独立引擎实例，不与整页翻译协调器共享 clientId。
        val engine = graph.createPageTranslationEngine(settings.targetLanguageTag)
        val cancelled = AtomicBoolean(false)
        val progress = AlertDialog.Builder(activity)
            .setMessage(R.string.web_selection_translating)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        progress.setOnDismissListener {
            cancelled.set(true)
            engine.close()
        }
        progress.show()
        engine.prepare(sourceLanguageTag) { prepared ->
            if (cancelled.get()) return@prepare
            if (prepared.isFailure) {
                activity.runOnUiThread {
                    progress.dismiss()
                    toast(activity.getString(R.string.browser_translation_failed))
                }
                return@prepare
            }
            engine.translate(selectedText) { translated ->
                activity.runOnUiThread {
                    if (cancelled.get()) return@runOnUiThread
                    val result = translated.getOrElse {
                        progress.dismiss()
                        toast(activity.getString(R.string.browser_translation_failed))
                        return@runOnUiThread
                    }
                    progress.setOnDismissListener(null)
                    progress.dismiss()
                    engine.close()
                    showSelectedTranslationResult(result)
                }
            }
        }
    }

    /**
     * 结果使用只读系统对话框，避免为一次性译文建立新的持久页面状态。
     * 复制动作明确使用译文标签，剪贴板内容不混入原网页 URL 或源语种信息。
     * 关闭对话框即释放字符串引用；没有隐式替换网页 DOM 或开启整页翻译开关。
     */
    private fun showSelectedTranslationResult(translatedText: String) {
        AlertDialog.Builder(activity)
            .setTitle(R.string.web_selection_translation_result)
            .setMessage(translatedText)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.web_selection_copy_result) { _, _ ->
                activity.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(
                    ClipData.newPlainText(activity.getString(R.string.web_selection_translation_result), translatedText),
                )
                toast(activity.getString(R.string.web_selection_result_copied))
            }
            .show()
    }

    /** 翻译反馈统一使用短 Toast，与浏览页其他入口保持一致。 */
    private fun toast(message: String) {
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        // 动态内容轮询间隔；脚本侧只在 DOM 标记为 dirty 时才真正翻译新增节点。
        const val TRANSLATION_DYNAMIC_POLL_INTERVAL_MS = 1_000L
    }
}
