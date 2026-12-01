package com.leapsea.aibrowser.data.localization

import android.content.Context
import com.leapsea.aibrowser.domain.localization.AppLanguage
import com.leapsea.aibrowser.domain.localization.AppLanguageSettingsRepository

class SharedPreferencesAppLanguageSettingsRepository(context: Context) :
    AppLanguageSettingsRepository {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun load(): AppLanguage =
        AppLanguage.fromStorageKey(preferences.getString(KEY_LANGUAGE, null))

    override fun save(language: AppLanguage) {
        check(preferences.edit().putString(KEY_LANGUAGE, language.storageKey).commit()) {
            "无法保存应用语言设置"
        }
    }

    private companion object {
        const val PREFERENCES_NAME = "app_language_settings"
        const val KEY_LANGUAGE = "language"
    }
}
