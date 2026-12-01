package com.leapsea.aibrowser.data.bookmarks

import android.content.Context
import com.leapsea.aibrowser.domain.bookmarks.HomePageDestination
import com.leapsea.aibrowser.domain.bookmarks.HomePagePolicy
import com.leapsea.aibrowser.domain.bookmarks.HomePageSettingsRepository

class SharedPreferencesHomePageSettingsRepository(context: Context) : HomePageSettingsRepository {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun load(): HomePageDestination {
        if (preferences.getString(KEY_MODE, MODE_BOOKMARKS) != MODE_CUSTOM) {
            return HomePageDestination.Bookmarks
        }
        val raw = preferences.getString(KEY_CUSTOM_URL, "").orEmpty()
        return runCatching { HomePagePolicy.customUrl(raw) }
            .getOrDefault(HomePageDestination.Bookmarks)
    }

    override fun save(destination: HomePageDestination) {
        preferences.edit().apply {
            when (destination) {
                HomePageDestination.Bookmarks -> putString(KEY_MODE, MODE_BOOKMARKS)
                is HomePageDestination.CustomUrl -> {
                    putString(KEY_MODE, MODE_CUSTOM)
                    putString(KEY_CUSTOM_URL, destination.url)
                }
            }
        }.apply()
    }

    companion object {
        private const val PREFERENCES_NAME = "browser_settings"
        private const val KEY_MODE = "home_page_mode"
        private const val KEY_CUSTOM_URL = "home_page_custom_url"
        private const val MODE_BOOKMARKS = "bookmarks"
        private const val MODE_CUSTOM = "custom"
    }
}
