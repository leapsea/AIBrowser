package com.leapsea.aibrowser.data.moretoolbar

import android.annotation.SuppressLint
import android.content.Context
import com.leapsea.aibrowser.domain.moretoolbar.MoreToolbarCatalog
import com.leapsea.aibrowser.domain.moretoolbar.MoreToolbarConfiguration
import com.leapsea.aibrowser.domain.moretoolbar.MoreToolbarConfigurationPolicy
import com.leapsea.aibrowser.domain.moretoolbar.MoreToolbarConfigurationRepository
import org.json.JSONArray

@SuppressLint("UseKtx") // commit() 让设置页在保存失败时可以立即回滚 UI。
class SharedPreferencesMoreToolbarConfigurationRepository(context: Context) :
    MoreToolbarConfigurationRepository {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun load(catalog: MoreToolbarCatalog): MoreToolbarConfiguration =
        MoreToolbarConfigurationPolicy.reconcile(
            catalog = catalog,
            savedOrder = preferences.getString(KEY_ORDER, null)?.toStringListOrNull(),
            savedEnabled = preferences.getString(KEY_ENABLED, null)?.toStringListOrNull()?.toSet(),
        )

    override fun save(configuration: MoreToolbarConfiguration) {
        check(
            preferences.edit()
                .putString(KEY_ORDER, JSONArray(configuration.orderedToolIds).toString())
                .putString(KEY_ENABLED, JSONArray(configuration.enabledToolIds.toList()).toString())
                .commit(),
        ) { "Unable to persist more toolbar configuration" }
    }

    private fun String.toStringListOrNull(): List<String>? = runCatching {
        val values = JSONArray(this)
        List(values.length()) { values.getString(it) }
    }.getOrNull()

    private companion object {
        const val PREFERENCES_NAME = "more_toolbar_configuration"
        const val KEY_ORDER = "ordered_tool_ids"
        const val KEY_ENABLED = "enabled_tool_ids"
    }
}
