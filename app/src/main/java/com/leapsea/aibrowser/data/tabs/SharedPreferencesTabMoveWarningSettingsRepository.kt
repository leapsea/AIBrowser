package com.leapsea.aibrowser.data.tabs

import android.annotation.SuppressLint
import android.content.Context
import com.leapsea.aibrowser.domain.tabs.TabMoveWarningSettingsRepository

@SuppressLint("UseKtx") // commit() failure is surfaced instead of silently dropping the choice.
class SharedPreferencesTabMoveWarningSettingsRepository(context: Context) :
    TabMoveWarningSettingsRepository {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun shouldShowWarning(): Boolean = !preferences.getBoolean(KEY_SUPPRESSED, false)

    override fun suppressFutureWarnings() {
        check(preferences.edit().putBoolean(KEY_SUPPRESSED, true).commit()) {
            "Unable to persist tab move warning preference"
        }
    }

    override fun restoreWarnings() {
        check(preferences.edit().remove(KEY_SUPPRESSED).commit()) {
            "Unable to restore tab move warnings"
        }
    }

    companion object {
        const val PREFERENCES_NAME = "tab_group_settings"
        const val KEY_SUPPRESSED = "cross_group_move_warning_suppressed"
    }
}
