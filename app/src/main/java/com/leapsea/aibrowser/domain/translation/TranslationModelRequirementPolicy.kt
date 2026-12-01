package com.leapsea.aibrowser.domain.translation

/** 网页翻译需要源、目标两个独立模型；缓存集合是唯一下载状态事实来源。 */
object TranslationModelRequirementPolicy {
    fun missingLanguageTags(
        sourceLanguageTag: String,
        targetLanguageTag: String,
        downloadedLanguageTags: Set<String>,
    ): Set<String> = linkedSetOf(sourceLanguageTag, targetLanguageTag) - downloadedLanguageTags
}
