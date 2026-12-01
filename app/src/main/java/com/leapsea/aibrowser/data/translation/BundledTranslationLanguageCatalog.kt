package com.leapsea.aibrowser.data.translation

import com.leapsea.aibrowser.domain.translation.TranslationLanguageCatalog
/**
 * 与当前 ML Kit Translate 17.0.3 支持范围对齐的应用内语种目录。
 *
 * 列表留在应用代码中，令设置页选择语种时也无需在 :web 进程装载 ML Kit。
 * 升级 Translate 依赖时，应同步这份目录并由架构测试锁定边界。
 */
class BundledTranslationLanguageCatalog : TranslationLanguageCatalog {
    override fun supportedLanguageTags(): List<String> = SUPPORTED_LANGUAGE_TAGS

    private companion object {
        val SUPPORTED_LANGUAGE_TAGS = listOf(
            "af", "ar", "be", "bg", "bn", "ca", "cs", "cy", "da", "de",
            "el", "en", "eo", "es", "et", "fa", "fi", "fr", "ga", "gl",
            "gu", "he", "hi", "hr", "ht", "hu", "id", "is", "it", "ja",
            "ka", "kn", "ko", "lt", "lv", "mk", "mr", "ms", "mt", "nl",
            "no", "pl", "pt", "ro", "ru", "sk", "sl", "sq", "sv", "sw",
            "ta", "te", "th", "tl", "tr", "uk", "ur", "vi", "zh",
        )
    }
}
