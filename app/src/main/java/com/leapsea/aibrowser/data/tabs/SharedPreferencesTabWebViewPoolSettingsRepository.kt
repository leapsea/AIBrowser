package com.leapsea.aibrowser.data.tabs

import android.annotation.SuppressLint
import android.content.Context
import com.leapsea.aibrowser.domain.tabs.TabWebViewPoolPolicy
import com.leapsea.aibrowser.domain.tabs.TabWebViewPoolSettings
import com.leapsea.aibrowser.domain.tabs.TabWebViewPoolSettingsRepository

/**
 * 实时 WebView 配额与 Tab 展示设置共享存储域，不进入网页 Profile。
 * commit 同步结果用于设置页立即回滚，不把未落盘值当作已生效状态。
 */
@SuppressLint("UseKtx") // commit() 失败必须同步返回设置页。
class SharedPreferencesTabWebViewPoolSettingsRepository(context: Context) :
    TabWebViewPoolSettingsRepository {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun load(): TabWebViewPoolSettings = TabWebViewPoolSettings(
        maxLiveWebViews = TabWebViewPoolPolicy.normalizeStored(
            preferences.getInt(KEY_MAX_LIVE_WEB_VIEWS, TabWebViewPoolPolicy.DEFAULT_SIZE),
        ),
    )

    override fun save(settings: TabWebViewPoolSettings) {
        val size = TabWebViewPoolPolicy.requireSelectable(settings.maxLiveWebViews)
        check(preferences.edit().putInt(KEY_MAX_LIVE_WEB_VIEWS, size).commit()) {
            "无法保存实时页面数量"
        }
    }

    private companion object {
        const val PREFERENCES_NAME = "tab_group_settings"
        const val KEY_MAX_LIVE_WEB_VIEWS = "max_live_web_views"
    }
}
