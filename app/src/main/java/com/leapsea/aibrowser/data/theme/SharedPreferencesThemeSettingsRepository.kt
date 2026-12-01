package com.leapsea.aibrowser.data.theme

import android.content.Context
import com.leapsea.aibrowser.domain.theme.ThemePalette
import com.leapsea.aibrowser.domain.theme.ThemeSettingsRepository

class SharedPreferencesThemeSettingsRepository(context: Context) : ThemeSettingsRepository {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun load(): ThemePalette =
        ThemePalette.fromStorageKey(preferences.getString(KEY_PRIMARY_PALETTE, null))

    override fun save(palette: ThemePalette) {
        check(preferences.edit().putString(KEY_PRIMARY_PALETTE, palette.storageKey).commit()) {
            "无法保存主色设置"
        }
    }

    private companion object {
        const val PREFERENCES_NAME = "theme_settings"
        const val KEY_PRIMARY_PALETTE = "primary_palette"
    }
}
