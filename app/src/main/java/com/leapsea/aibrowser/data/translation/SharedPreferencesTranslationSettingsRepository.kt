package com.leapsea.aibrowser.data.translation

import android.content.Context
import com.leapsea.aibrowser.domain.translation.TranslationSettings
import com.leapsea.aibrowser.domain.translation.TranslationSettingsRepository

/**
 * 只保存全局目标语言与下载网络约束，不保存任何 Tab 自动翻译开关。
 *
 * 使用同步 commit 是为了向设置页报告真实落盘结果；失败时调用方会恢复原来的控件投影。
 * 读取路径对缺失值容错，使旧版本升级后仍保持中文作为默认目标语言。
 */
class SharedPreferencesTranslationSettingsRepository(
    context: Context,
) : TranslationSettingsRepository {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    // 空字符串不具备语言语义，和缺失键一样回退到中文。
    override fun load(): TranslationSettings = TranslationSettings(
        targetLanguageTag = preferences.getString(KEY_TARGET_LANGUAGE, null)
            ?.takeIf(String::isNotBlank)
            ?: TranslationSettings.DEFAULT_TARGET_LANGUAGE_TAG,
        wifiOnlyModelDownload = preferences.getBoolean(KEY_WIFI_ONLY, true),
    )

    override fun save(settings: TranslationSettings) {
        // Repository 是持久化边界，不能把无效标签扩散到 Translator 构造阶段。
        require(settings.targetLanguageTag.isNotBlank()) { "TARGET_LANGUAGE_REQUIRED" }
        check(
            preferences.edit()
                .putString(KEY_TARGET_LANGUAGE, settings.targetLanguageTag)
                .putBoolean(KEY_WIFI_ONLY, settings.wifiOnlyModelDownload)
                .commit(),
        ) { "无法保存翻译设置" }
    }

    private companion object {
        const val PREFERENCES_NAME = "translation_settings"
        const val KEY_TARGET_LANGUAGE = "target_language"
        const val KEY_WIFI_ONLY = "wifi_only_model_download"
    }
}
