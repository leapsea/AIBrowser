package com.leapsea.aibrowser.data.translation

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.leapsea.aibrowser.core.AppLogger
import com.leapsea.aibrowser.domain.translation.TranslationModelManager

/**
 * ML Kit 显式模型管理适配器。
 *
 * 下载、完整性校验、版本更新和私有落盘均由 SDK 完成，浏览器下载器不会接触模型文件。
 * 英语模型通常内置于 SDK（依赖具体版本），其他语种需按需下载。
 */
class MlKitTranslationModelManager(
    private val manager: RemoteModelManager = RemoteModelManager.getInstance(),
) : TranslationModelManager {
    override fun downloadedLanguageTags(callback: (Result<Set<String>>) -> Unit) {
        // SDK 一次读取完整清单，避免模型管理页为每个候选语种分别跨进程查询。
        manager.getDownloadedModels(TranslateRemoteModel::class.java)
            .addOnSuccessListener { models ->
                // 优先使用规范化标签以对齐 legacy codes (iw -> he 等)，
                // 失败时回退到原始小写 code。英语模型始终视为可用。
                val tags = models.mapTo(linkedSetOf()) { model ->
                    TranslateLanguage.fromLanguageTag(model.language) ?: model.language.lowercase()
                }
                tags.add(TranslateLanguage.ENGLISH)
                callback(Result.success(tags))
            }
            .addOnFailureListener {
                AppLogger.error("Unable to list downloaded models", it)
                callback(Result.failure(it))
            }
    }

    override fun isDownloaded(languageTag: String, callback: (Result<Boolean>) -> Unit) {
        // 英语视为内置，始终返回已下载。
        if (languageTag == TranslateLanguage.ENGLISH) return callback(Result.success(true))
        
        val model = model(languageTag) ?: return callback(invalidLanguage(languageTag))
        manager.isModelDownloaded(model)
            .addOnSuccessListener { callback(Result.success(it)) }
            .addOnFailureListener { callback(Result.failure(it)) }
    }

    override fun download(
        languageTag: String,
        wifiOnly: Boolean,
        callback: (Result<Unit>) -> Unit,
    ) {
        if (languageTag == TranslateLanguage.ENGLISH) return callback(Result.success(Unit))

        val model = model(languageTag) ?: return callback(invalidLanguage(languageTag))
        val conditions = DownloadConditions.Builder().apply {
            if (wifiOnly) requireWifi()
        }.build()
        
        AppLogger.info("Starting ML Kit model download: $languageTag (wifiOnly=$wifiOnly)")
        manager.download(model, conditions)
            .addOnSuccessListener {
                AppLogger.info("ML Kit model download requested: $languageTag")
                callback(Result.success(Unit))
            }
            .addOnFailureListener {
                AppLogger.error("ML Kit model download failed: $languageTag", it)
                callback(Result.failure(it))
            }
            .addOnCompleteListener { task ->
                val error = task.exception
                AppLogger.info(
                    "ML Kit model download completed: $languageTag " +
                        "(successful=${task.isSuccessful}, canceled=${task.isCanceled}, " +
                        "exceptionType=${error?.javaClass?.name}, " +
                        "exceptionMessage=${error?.message}, " +
                        "causeType=${error?.cause?.javaClass?.name}, " +
                        "causeMessage=${error?.cause?.message})",
                )
            }
    }

    override fun delete(languageTag: String, callback: (Result<Unit>) -> Unit) {
        // 英语内置模型不可删除。
        if (languageTag == TranslateLanguage.ENGLISH) return callback(Result.success(Unit))

        val model = model(languageTag) ?: return callback(invalidLanguage(languageTag))
        manager.deleteDownloadedModel(model)
            .addOnSuccessListener { callback(Result.success(Unit)) }
            .addOnFailureListener {
                AppLogger.error("ML Kit model deletion failed: $languageTag", it)
                callback(Result.failure(it))
            }
    }

    private fun model(languageTag: String): TranslateRemoteModel? {
        val code = TranslateLanguage.fromLanguageTag(languageTag) ?: return null
        // 英语不是远程模型，不能通过 RemoteModelManager 操作。
        if (code == TranslateLanguage.ENGLISH) return null
        return TranslateRemoteModel.Builder(code).build()
    }

    private fun <T> invalidLanguage(languageTag: String): Result<T> =
        Result.failure(IllegalArgumentException("UNSUPPORTED_TRANSLATION_LANGUAGE:$languageTag"))
}
