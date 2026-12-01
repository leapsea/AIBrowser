package com.leapsea.aibrowser.ui.settings

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.appGraph
import com.leapsea.aibrowser.ui.base.BaseChildActivity
import com.leapsea.aibrowser.ui.base.ScreenViewModelFactory

/**
 * 设置分类的独立页面：与“收藏”一样以 Activity 打开，进入与返回使用系统页面切换动画。
 *
 * 页面按 [EXTRA_SECTION] 把对应分区布局填入滚动容器，并只创建该分类的绑定器，
 * 其他分类的控件与仓储投影不会被加载。业务值仍以各 Repository 为事实来源。
 * 隐私分类暂存的恢复令牌经 setResult 交回设置一级页，再由一级页转交浏览器。
 */
class SettingsSectionActivity : BaseChildActivity() {
    private val graph by lazy { appGraph }
    private val viewModel: SettingsSectionViewModel by viewModels {
        ScreenViewModelFactory(::SettingsSectionViewModel)
    }
    private lateinit var section: SettingsSection

    // SAF 启动器必须在 onCreate 之前注册；只有隐私分类会触发它们。
    private val browserDataExportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        // 系统只返回这次写入的文档 URI，应用不持久化其父目录或访问授权。
        if (uri != null) privacySection.exportBrowserData(uri)
    }
    private val browserDataImportLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        // 输入 URI 在回调内一次性读取，不申请可跨重启复用的目录权限。
        if (uri != null) privacySection.readBrowserDataBackup(uri)
    }

    private val appearanceSection by lazy {
        // 语言与主题变化重建本页；一级页回到前台时由 ThemedActivity 自行检测并重建。
        AppearanceSettingsSection(this, graph, ::dp) { recreate() }
    }
    private val browsingSection by lazy { BrowsingSettingsSection(this, graph) }
    private val translationSection by lazy { TranslationSettingsSection(this, graph, ::dp) }
    private val videoSection by lazy { VideoSettingsSection(this, graph) }
    private val compatibilitySection by lazy { CompatibilitySettingsSection(this, graph) }
    private val tabsSection by lazy { TabsSettingsSection(this, graph) }
    private val diagnosticsSection by lazy { DiagnosticsSettingsSection(this, graph) }
    private val privacySection: PrivacySettingsSection by lazy {
        PrivacySettingsSection(
            activity = this,
            graph = graph,
            launchExport = { fileName -> browserDataExportLauncher.launch(fileName) },
            launchImport = { mimeTypes -> browserDataImportLauncher.launch(mimeTypes) },
            onRestoreStaged = { token ->
                setResult(
                    RESULT_OK,
                    Intent().putExtra(BrowserDataTransferContract.EXTRA_RESTORE_TOKEN, token),
                )
                finishAfterTransition()
            },
        )
    }
    // 配置重建（如旋转）后的首次显示保留输入框中尚未保存的草稿。
    private var restoreDraftsAfterRecreation = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val requested = SettingsSection.fromName(intent.getStringExtra(EXTRA_SECTION))
        val layoutRes = requested?.layoutRes
        if (requested == null || layoutRes == null) {
            // 入口参数无效或该分类有专用页面时直接结束，不展示空白页。
            finish()
            return
        }
        section = requested
        restoreDraftsAfterRecreation = savedInstanceState != null
        setChildContentView(R.layout.activity_settings_section, section.titleRes)
        val body = findViewById<LinearLayout>(R.id.settings_section_body)
        // 分区布局根节点默认隐藏（原为页内切换设计），独立页面中始终可见。
        layoutInflater.inflate(layoutRes, body, true)
        body.getChildAt(body.childCount - 1).visibility = View.VISIBLE
        when (section) {
            SettingsSection.APPEARANCE -> appearanceSection.bind()
            SettingsSection.BROWSING -> browsingSection.bind()
            SettingsSection.TRANSLATION -> translationSection.bind(intent)
            SettingsSection.VIDEO -> videoSection.bind()
            SettingsSection.COMPATIBILITY -> compatibilitySection.bind()
            SettingsSection.TABS -> tabsSection.bind()
            SettingsSection.PRIVACY -> privacySection.bind()
            SettingsSection.DIAGNOSTICS -> diagnosticsSection.bind()
            SettingsSection.BOOKMARKS -> Unit
        }
        // 首次进入翻译分类时读取一次 SDK 模型状态；重建后不重复刷新。
        if (section == SettingsSection.TRANSLATION && viewModel.consumeTranslationRefresh()) {
            graph.translationModelManagementCoordinator.refresh()
        }
    }

    /** 浏览器或下载通知再次打开翻译页时复用当前实例，更新来源语言并重新读取模型状态。 */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!::section.isInitialized || section != SettingsSection.TRANSLATION) return
        translationSection.updateSourceLanguage(intent)
        translationSection.render()
        graph.translationModelManagementCoordinator.refresh()
    }

    override fun onResume() {
        super.onResume()
        if (!::section.isInitialized) return
        when (section) {
            SettingsSection.APPEARANCE -> appearanceSection.render()
            SettingsSection.BROWSING -> browsingSection.render(restoreDrafts = restoreDraftsAfterRecreation)
            SettingsSection.TRANSLATION -> translationSection.render()
            SettingsSection.VIDEO -> videoSection.render()
            SettingsSection.COMPATIBILITY -> compatibilitySection.render(restoreDrafts = restoreDraftsAfterRecreation)
            SettingsSection.TABS -> tabsSection.render()
            SettingsSection.PRIVACY, SettingsSection.DIAGNOSTICS, SettingsSection.BOOKMARKS -> Unit
        }
        restoreDraftsAfterRecreation = false
    }

    override fun onDestroy() {
        // 先关闭翻译分区的 UI 门并退订进程级状态，再进入父类销毁流程。
        if (::section.isInitialized && section == SettingsSection.TRANSLATION) translationSection.unbind()
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val EXTRA_SECTION = "settings_section"

        /** 打开某个设置分类；翻译分类可携带浏览页识别出的来源语言。 */
        internal fun intent(context: Context, section: SettingsSection, sourceLanguageTag: String? = null): Intent =
            Intent(context, SettingsSectionActivity::class.java)
                .putExtra(EXTRA_SECTION, section.name)
                .apply {
                    if (!sourceLanguageTag.isNullOrBlank()) {
                        putExtra(SettingsActivity.EXTRA_PAGE_SOURCE_LANGUAGE_TAG, sourceLanguageTag)
                    }
                }
    }
}
