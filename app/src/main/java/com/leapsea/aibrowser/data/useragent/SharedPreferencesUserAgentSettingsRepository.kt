package com.leapsea.aibrowser.data.useragent

import android.content.Context
import com.leapsea.aibrowser.domain.useragent.UserAgentSettings
import com.leapsea.aibrowser.domain.useragent.UserAgentSettingsRepository

class SharedPreferencesUserAgentSettingsRepository(context: Context) : UserAgentSettingsRepository {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun load(): UserAgentSettings = UserAgentSettings(
        mobileOverride = preferences.getString(KEY_MOBILE_OVERRIDE, null),
        desktopOverride = preferences.getString(KEY_DESKTOP_OVERRIDE, null),
    )

    override fun save(settings: UserAgentSettings) {
        check(
            preferences.edit()
                .putNullableString(KEY_MOBILE_OVERRIDE, settings.mobileOverride)
                .putNullableString(KEY_DESKTOP_OVERRIDE, settings.desktopOverride)
                .commit()
        ) { "无法保存 User-Agent 设置" }
    }

    private fun android.content.SharedPreferences.Editor.putNullableString(
        key: String,
        value: String?,
    ): android.content.SharedPreferences.Editor =
        if (value == null) remove(key) else putString(key, value)

    private companion object {
        const val PREFERENCES_NAME = "user_agent_settings"
        const val KEY_MOBILE_OVERRIDE = "mobile_override"
        const val KEY_DESKTOP_OVERRIDE = "desktop_override"
    }
}
