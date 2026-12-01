package com.leapsea.aibrowser.domain.localization

/** 用户可见的应用语言选项。持久化始终使用稳定 key，避免依赖枚举顺序。 */
enum class AppLanguage(
    val storageKey: String,
    val languageTag: String?,
) {
    SYSTEM("system", null),
    SIMPLIFIED_CHINESE("simplified_chinese", "zh-CN"),
    ENGLISH("english", "en"),
    ;

    companion object {
        val DEFAULT: AppLanguage = SYSTEM

        fun fromStorageKey(value: String?): AppLanguage =
            entries.firstOrNull { it.storageKey == value } ?: DEFAULT
    }

    /** 返回当前内置资源真正可呈现的语言；其他系统语言按默认资源回退简体中文。 */
    fun resolvedSupportedLanguageTag(systemLanguageTags: Iterable<String>): String =
        languageTag ?: systemLanguageTags.firstNotNullOfOrNull { tag ->
            when (tag.substringBefore('-').substringBefore('_').lowercase()) {
                "en" -> ENGLISH.languageTag
                "zh" -> SIMPLIFIED_CHINESE.languageTag
                else -> null
            }
        } ?: SIMPLIFIED_CHINESE.languageTag!!
}

interface AppLanguageSettingsRepository {
    fun load(): AppLanguage
    fun save(language: AppLanguage)
}
