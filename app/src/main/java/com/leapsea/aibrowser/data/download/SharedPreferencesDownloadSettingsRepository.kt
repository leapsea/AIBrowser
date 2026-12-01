package com.leapsea.aibrowser.data.download

import android.content.Context
import com.leapsea.aibrowser.domain.download.DownloadSettings
import com.leapsea.aibrowser.domain.download.DownloadSettingsRepository
import com.leapsea.aibrowser.domain.download.DownloadActiveSortOrder
import com.leapsea.aibrowser.domain.download.DownloadConcurrencyPolicy
import com.leapsea.aibrowser.domain.download.DownloadThreadPolicy

class SharedPreferencesDownloadSettingsRepository(context: Context) : DownloadSettingsRepository {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun load(): DownloadSettings = DownloadSettings(
        parallelConnections = preferences.getInt(KEY_PARALLEL_CONNECTIONS, DownloadThreadPolicy.DEFAULT_CONNECTIONS)
            .coerceIn(DownloadThreadPolicy.MIN_CONNECTIONS, DownloadThreadPolicy.MAX_CONNECTIONS),
        maxConcurrentDownloads = preferences.getInt(
            KEY_MAX_CONCURRENT_DOWNLOADS,
            DownloadConcurrencyPolicy.DEFAULT_DOWNLOADS,
        ).coerceIn(DownloadConcurrencyPolicy.MIN_DOWNLOADS, DownloadConcurrencyPolicy.MAX_DOWNLOADS),
        wifiOnly = preferences.getBoolean(KEY_WIFI_ONLY, false),
        overwriteExisting = preferences.getBoolean(KEY_OVERWRITE_EXISTING, false),
        destinationTreeUri = preferences.getString(KEY_DESTINATION_TREE_URI, null)?.takeIf(String::isNotBlank),
        activeSortOrder = runCatching {
            DownloadActiveSortOrder.valueOf(preferences.getString(KEY_ACTIVE_SORT_ORDER, null).orEmpty())
        }.getOrDefault(DownloadActiveSortOrder.RUNNING_FIRST),
    )

    override fun save(settings: DownloadSettings) {
        DownloadThreadPolicy.requireValid(settings.parallelConnections)
        DownloadConcurrencyPolicy.requireValid(settings.maxConcurrentDownloads)
        val editor = preferences.edit()
            .putInt(KEY_PARALLEL_CONNECTIONS, settings.parallelConnections)
            .putInt(KEY_MAX_CONCURRENT_DOWNLOADS, settings.maxConcurrentDownloads)
            .putBoolean(KEY_WIFI_ONLY, settings.wifiOnly)
            .putBoolean(KEY_OVERWRITE_EXISTING, settings.overwriteExisting)
            .putString(KEY_ACTIVE_SORT_ORDER, settings.activeSortOrder.name)
        if (settings.destinationTreeUri.isNullOrBlank()) editor.remove(KEY_DESTINATION_TREE_URI)
        else editor.putString(KEY_DESTINATION_TREE_URI, settings.destinationTreeUri)
        check(editor.commit()) {
            "无法保存下载设置"
        }
    }

    private companion object {
        const val PREFERENCES_NAME = "download_settings"
        const val KEY_PARALLEL_CONNECTIONS = "parallel_connections"
        const val KEY_MAX_CONCURRENT_DOWNLOADS = "max_concurrent_downloads"
        const val KEY_WIFI_ONLY = "wifi_only"
        const val KEY_OVERWRITE_EXISTING = "overwrite_existing"
        const val KEY_DESTINATION_TREE_URI = "destination_tree_uri"
        const val KEY_ACTIVE_SORT_ORDER = "active_sort_order"
    }
}
