package com.leapsea.aibrowser.data.webdisplay

import android.content.Context
import com.leapsea.aibrowser.domain.webdisplay.TextZoomPolicy
import com.leapsea.aibrowser.domain.webdisplay.WebDisplaySettings
import com.leapsea.aibrowser.domain.webdisplay.WebDisplaySettingsRepository

/**
 * 字号缩放是轻量应用偏好，不进入业务数据库或 WebView 站点存储。
 * 同步提交保证设置页退出前已落盘，不让 BrowserActivity 读到旧值。
 */
class SharedPreferencesWebDisplaySettingsRepository(context: Context) : WebDisplaySettingsRepository {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun load(): WebDisplaySettings = WebDisplaySettings(
        textZoomPercent = TextZoomPolicy.normalizeStored(
            preferences.getInt(KEY_TEXT_ZOOM_PERCENT, TextZoomPolicy.DEFAULT_PERCENT),
        ),
    )

    override fun save(settings: WebDisplaySettings) {
        // 保存边界再校验一次，避免未来新入口绕过 UI 刻度约束。
        val percent = TextZoomPolicy.requireSelectable(settings.textZoomPercent)
        check(preferences.edit().putInt(KEY_TEXT_ZOOM_PERCENT, percent).commit()) {
            "无法保存网页字号设置"
        }
    }

    private companion object {
        const val PREFERENCES_NAME = "web_display_settings"
        const val KEY_TEXT_ZOOM_PERCENT = "text_zoom_percent"
    }
}
