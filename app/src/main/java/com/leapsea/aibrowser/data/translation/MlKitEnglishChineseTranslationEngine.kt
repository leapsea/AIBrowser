package com.leapsea.aibrowser.data.translation

import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.leapsea.aibrowser.core.AppLogger
import com.leapsea.aibrowser.domain.translation.TextTranslationEngine

/**
 * Activity 范围的 ML Kit 适配器；网页文本只交给端侧 Translator。
 *
 * 源语言来自当前网页识别结果，目标语言由应用级设置传入。实例不跨语种组合复用。
 * Translator 持有原生资源，因此所有异步入口先检查 closed，并由 BrowserActivity 最终关闭。
 * 模型下载由模型管理页显式完成；Service 在构造本实例前再次确认两个模型均已落盘。
 */
class MlKitTextTranslationEngine(
    private val sourceLanguageTag: String,
    targetLanguageTag: String,
) : TextTranslationEngine {
    private val translator: Translator = Translation.getClient(
        TranslatorOptions.Builder()
            .setSourceLanguage(
                requireNotNull(TranslateLanguage.fromLanguageTag(sourceLanguageTag)) {
                    "UNSUPPORTED_TRANSLATION_LANGUAGE:$sourceLanguageTag"
                },
            )
            .setTargetLanguage(
                requireNotNull(TranslateLanguage.fromLanguageTag(targetLanguageTag)) {
                    "UNSUPPORTED_TRANSLATION_LANGUAGE:$targetLanguageTag"
                },
            )
            .build(),
    )
    private var closed = false

    override fun prepare(sourceLanguageTag: String, callback: (Result<Unit>) -> Unit) {
        // 关闭或语种不匹配时不能复用 Translator；模型下载不属于这个端口。
        if (closed) {
            callback(Result.failure(IllegalStateException("TRANSLATOR_CLOSED")))
            return
        }
        if (sourceLanguageTag != this.sourceLanguageTag) {
            callback(Result.failure(IllegalArgumentException("SOURCE_LANGUAGE_CHANGED")))
            return
        }
        callback(Result.success(Unit))
    }

    override fun translate(text: String, callback: (Result<String>) -> Unit) {
        // 每段调用独立返回，排序和过期回调隔离由 Coordinator 统一负责。
        if (closed) {
            callback(Result.failure(IllegalStateException("TRANSLATOR_CLOSED")))
            return
        }
        translator.translate(text)
            .addOnSuccessListener { callback(Result.success(it)) }
            .addOnFailureListener {
                AppLogger.error("Translation failed from $sourceLanguageTag", it)
                callback(Result.failure(it))
            }
    }

    override fun close() {
        // close 幂等，覆盖 Activity 重建和异常销毁可能出现的重复释放。
        if (closed) return
        closed = true
        translator.close()
    }
}
