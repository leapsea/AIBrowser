package com.leapsea.aibrowser.ui.settings

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.window.OnBackInvokedDispatcher
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.ui.base.BaseChildActivity
import com.leapsea.aibrowser.ui.base.ScreenViewModelFactory
import com.leapsea.aibrowser.ui.bookmarks.BookmarkManagementActivity
import com.leapsea.aibrowser.ui.bookmarks.BookmarkManagementContract

/**
 * 设置一级页：只负责分类发现。每个分类都以独立 Activity 打开——收藏是虚拟化列表页
 * [BookmarkManagementActivity]，其余分类是 [SettingsSectionActivity]——进入与返回统一使用系统页面切换动画。
 *
 * 分类元数据由 [SettingsSection] 集中维护，Activity 不硬编码入口数量或展示顺序。
 * 子页面的结果都经本页转交浏览器：收藏数据变化延迟到退出设置时一次通知；
 * 打开收藏或暂存浏览器数据恢复则立即转交并结束设置。
 */
class SettingsActivity : BaseChildActivity() {
    private val viewModel: SettingsViewModel by viewModels {
        ScreenViewModelFactory(::SettingsViewModel)
    }

    /**
     * 收藏管理页只返回值对象：数据变化累积到 [SettingsViewModel.bookmarkChangesPending]，
     * 用户点击收藏时 URL 与打开目标立即转交浏览器，由浏览器统一校验 URL 和选择 Tab。
     */
    private val bookmarkManagementLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        handleBookmarkManagementResult(result.resultCode, result.data)
    }

    /** 分类页只有“暂存浏览器数据恢复”会返回结果，令牌原样转交浏览器并结束设置。 */
    private val sectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val token = result.data?.getStringExtra(BrowserDataTransferContract.EXTRA_RESTORE_TOKEN)
        if (result.resultCode != RESULT_OK || token.isNullOrBlank()) return@registerForActivityResult
        setResult(RESULT_OK, Intent().putExtra(BrowserDataTransferContract.EXTRA_RESTORE_TOKEN, token))
        finishAfterTransition()
    }

    private lateinit var settingsCategoryMenu: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        viewModel.restore(savedInstanceState?.getBoolean(STATE_BOOKMARK_CHANGES_PENDING) == true)
        setChildContentView(R.layout.activity_settings, R.string.settings_title)
        setChildBackAction(::finishSettings)
        settingsCategoryMenu = findViewById(R.id.settings_category_menu)
        renderCategoryMenu()
        registerPredictiveBackNavigation()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(STATE_BOOKMARK_CHANGES_PENDING, viewModel.bookmarkChangesPending)
        super.onSaveInstanceState(outState)
    }

    @SuppressLint("GestureBackNavigation", "MissingSuperCall")
    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        finishSettings()
    }

    /**
     * Android 13 及以上由系统返回分发器接管手势，行为必须与工具栏返回和旧版返回键一致，
     * 都经 [finishSettings] 带上收藏变化结果。
     */
    private fun registerPredictiveBackNavigation() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
                finishSettings()
            }
        }
    }

    /**
     * 分类行使用同一布局和枚举配置；contentDescription 合并标题与摘要，
     * 让 TalkBack 一次读出入口用途和导航动作。
     */
    private fun renderCategoryMenu() {
        settingsCategoryMenu.removeAllViews()
        SettingsSection.entries.forEach { section ->
            val row = layoutInflater.inflate(
                R.layout.item_settings_category,
                settingsCategoryMenu,
                false,
            ).apply {
                id = section.menuViewId
                findViewById<ImageView>(R.id.settings_category_icon).setImageResource(section.iconRes)
                findViewById<TextView>(R.id.settings_category_title).setText(section.titleRes)
                findViewById<TextView>(R.id.settings_category_summary).setText(section.summaryRes)
                contentDescription = getString(
                    R.string.settings_category_row_description,
                    getString(section.titleRes),
                    getString(section.summaryRes),
                )
                setOnClickListener { openSection(section) }
            }
            settingsCategoryMenu.addView(row)
        }
    }

    private fun openSection(section: SettingsSection) {
        if (section == SettingsSection.BOOKMARKS) {
            bookmarkManagementLauncher.launch(Intent(this, BookmarkManagementActivity::class.java))
        } else {
            // 翻译分类沿用浏览页带来的来源语言，便于直接提示需要的模型。
            sectionLauncher.launch(
                SettingsSectionActivity.intent(this, section, intent.getStringExtra(EXTRA_PAGE_SOURCE_LANGUAGE_TAG)),
            )
        }
    }

    /**
     * 仅数据变更时继续留在设置，并把刷新信号延迟到设置页最终关闭。
     * 用户选择打开收藏时则透传原值并立即返回浏览器。
     */
    private fun handleBookmarkManagementResult(resultCode: Int, data: Intent?) {
        if (resultCode != RESULT_OK) return
        if (data?.getBooleanExtra(BookmarkManagementContract.EXTRA_CHANGED, false) == true) {
            viewModel.markBookmarksChanged()
        }
        if (data?.hasExtra(BookmarkManagementContract.EXTRA_OPEN_URL) != true) return
        data.putExtra(BookmarkManagementContract.EXTRA_CHANGED, viewModel.bookmarkChangesPending)
        setResult(RESULT_OK, data)
        finishAfterTransition()
    }

    private fun finishSettings() {
        if (viewModel.bookmarkChangesPending) {
            setResult(RESULT_OK, Intent().putExtra(BookmarkManagementContract.EXTRA_CHANGED, true))
        }
        finishAfterTransition()
    }

    companion object {
        // 翻译分区绑定器读取同一 extra，因此对同模块可见。
        internal const val EXTRA_PAGE_SOURCE_LANGUAGE_TAG = "page_source_language_tag"
        private const val STATE_BOOKMARK_CHANGES_PENDING = "bookmark_changes_pending"

        /** 浏览器缺少模型或下载通知被点击时直接打开翻译分类页，不代替用户发起网络下载。 */
        fun translationSettingsIntent(context: Context, sourceLanguageTag: String? = null): Intent =
            SettingsSectionActivity.intent(context, SettingsSection.TRANSLATION, sourceLanguageTag)

        /** 已开启翻译的浏览页可携带当前识别结果；未识别时仍保持普通设置入口。 */
        fun settingsIntent(context: Context, sourceLanguageTag: String? = null): Intent =
            Intent(context, SettingsActivity::class.java)
                .apply {
                    if (!sourceLanguageTag.isNullOrBlank()) {
                        putExtra(EXTRA_PAGE_SOURCE_LANGUAGE_TAG, sourceLanguageTag)
                    }
                }
    }
}
