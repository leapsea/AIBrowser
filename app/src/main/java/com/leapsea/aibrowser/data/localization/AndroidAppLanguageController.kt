package com.leapsea.aibrowser.data.localization

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import com.leapsea.aibrowser.domain.localization.AppLanguage

/**
 * 将领域层语言偏好转换为 Android Configuration。
 *
 * 这里不调用系统级 per-app locale API，避免语言切换重建仍承载 WebView 的 BrowserActivity。
 * 当前设置页会自行重建；应用级 Resources 同步更新，使后续界面、通知和内置首页使用新语言。
 */
object AndroidAppLanguageController {
    fun wrap(context: Context, language: AppLanguage): Context {
        val configuration = localizedConfiguration(context.resources.configuration, language)
        return context.createConfigurationContext(configuration)
    }

    @Suppress("DEPRECATION")
    fun applyInProcess(context: Context, language: AppLanguage) {
        val resources = context.applicationContext.resources
        resources.updateConfiguration(
            localizedConfiguration(resources.configuration, language),
            resources.displayMetrics,
        )
    }

    fun resolvedLocaleTag(language: AppLanguage): String =
        language.resolvedSupportedLanguageTag(
            Resources.getSystem().configuration.locales
                .let { locales -> List(locales.size()) { index -> locales[index].toLanguageTag() } }
        )

    private fun localizedConfiguration(
        source: Configuration,
        language: AppLanguage,
    ): Configuration = Configuration(source).apply {
        setLocales(targetLocales(language))
    }

    private fun targetLocales(language: AppLanguage): LocaleList =
        language.languageTag
            ?.let(LocaleList::forLanguageTags)
            ?.takeUnless { it.isEmpty }
            ?: Resources.getSystem().configuration.locales
}
