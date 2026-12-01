package com.leapsea.aibrowser.domain.translation

/** 应用级翻译偏好；Tab 是否自动翻译属于运行态，不能写入这里。 */
data class TranslationSettings(
    /** 该标签必须来自 [TranslationLanguageCatalog]，避免持久化 SDK 不支持的目标语种。 */
    val targetLanguageTag: String = DEFAULT_TARGET_LANGUAGE_TAG,
    val wifiOnlyModelDownload: Boolean = true,
) {
    companion object {
        const val DEFAULT_TARGET_LANGUAGE_TAG = "zh"
    }
}

interface TranslationSettingsRepository {
    /** 读取失败由实现回退安全默认值，不能让设置损坏阻止浏览器启动。 */
    fun load(): TranslationSettings
    fun save(settings: TranslationSettings)
}

/** 语言目录由 Data 层映射 ML Kit 支持范围，Domain 只传递稳定的 BCP-47 标签。 */
interface TranslationLanguageCatalog {
    fun supportedLanguageTags(): List<String>
}

/** 模型操作由 ML Kit 管理器拥有，应用下载器不得接触 SDK 的私有模型文件。 */
interface TranslationModelManager {
    /** 一次返回全部已落盘语种，模型管理页不按语种逐个发起 Binder 查询。 */
    fun downloadedLanguageTags(callback: (Result<Set<String>>) -> Unit)
    fun isDownloaded(languageTag: String, callback: (Result<Boolean>) -> Unit)
    fun download(languageTag: String, wifiOnly: Boolean, callback: (Result<Unit>) -> Unit)
    fun delete(languageTag: String, callback: (Result<Unit>) -> Unit)
}
