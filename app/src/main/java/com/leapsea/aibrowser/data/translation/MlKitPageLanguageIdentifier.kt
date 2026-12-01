package com.leapsea.aibrowser.data.translation

import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.languageid.LanguageIdentificationOptions
import com.google.mlkit.nl.languageid.LanguageIdentifier
import com.leapsea.aibrowser.domain.translation.PageLanguageIdentifier

/**
 * ML Kit 语言识别适配器；模型随 APK 提供，所有输入只在端侧短暂处理。
 * 调用方负责限制样本来源和时机，本类只执行有界识别并释放原生资源。
 */
class MlKitPageLanguageIdentifier : PageLanguageIdentifier, AutoCloseable {
    private val identifier: LanguageIdentifier = LanguageIdentification.getClient(
        LanguageIdentificationOptions.Builder()
            // 低置信结果宁可交给 UI 提示无法识别，也不能创建错误语种的 Translator。
            .setConfidenceThreshold(MIN_CONFIDENCE)
            .build(),
    )

    override fun identify(text: String, callback: (Result<String>) -> Unit) {
        val sample = text.trim().take(MAX_SAMPLE_LENGTH)
        if (sample.isBlank()) {
            callback(Result.failure(IllegalArgumentException("LANGUAGE_SAMPLE_REQUIRED")))
            return
        }
        identifier.identifyLanguage(sample)
            .addOnSuccessListener { callback(Result.success(it)) }
            .addOnFailureListener { callback(Result.failure(it)) }
    }

    override fun close() {
        // Service 销毁后不保留识别器线程与原生模型句柄。
        identifier.close()
    }

    private companion object {
        const val MIN_CONFIDENCE = 0.20f
        const val MAX_SAMPLE_LENGTH = 4_000
    }
}
