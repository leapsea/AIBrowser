package com.leapsea.aibrowser.data.search

import android.annotation.SuppressLint
import android.content.Context
import com.leapsea.aibrowser.domain.search.SearchResultLinkSettings
import com.leapsea.aibrowser.domain.search.SearchResultLinkSettingsRepository

/** 设置页依赖同步提交的结果，以便持久化失败时立即恢复真实状态。 */
@SuppressLint("UseKtx") // commit() 的返回值是设置页失败反馈的唯一可靠信号。
class SharedPreferencesSearchResultLinkSettingsRepository(context: Context) :
    SearchResultLinkSettingsRepository {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun load(): SearchResultLinkSettings = SearchResultLinkSettings(
        directLinks = preferences.getBoolean(KEY_DIRECT_LINKS, true),
    )

    override fun save(settings: SearchResultLinkSettings) {
        check(preferences.edit().putBoolean(KEY_DIRECT_LINKS, settings.directLinks).commit()) {
            "Unable to persist search result link preference"
        }
    }

    private companion object {
        const val PREFERENCES_NAME = "search_result_link_settings"
        const val KEY_DIRECT_LINKS = "direct_links"
    }
}
