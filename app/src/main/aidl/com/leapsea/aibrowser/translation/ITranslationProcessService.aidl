package com.leapsea.aibrowser.translation;

import com.leapsea.aibrowser.translation.ITranslationResultCallback;

/**
 * :web 进程与按需 :translation 进程之间的窄接口。
 * 模型 URL、DownloadManager 标识和 SDK 私有文件都不得跨进程暴露。
 */
interface ITranslationProcessService {
    void downloadedModelLanguageTags(ITranslationResultCallback callback);
    void isModelDownloaded(String languageTag, ITranslationResultCallback callback);
    void downloadModel(String languageTag, boolean wifiOnly, ITranslationResultCallback callback);
    void deleteModel(String languageTag, ITranslationResultCallback callback);
    void identifyLanguage(String text, ITranslationResultCallback callback);
    void prepareEngine(String clientId, String sourceLanguageTag, String targetLanguageTag,
        ITranslationResultCallback callback);
    void translate(String clientId, String text, ITranslationResultCallback callback);
    void closeEngine(String clientId);
}
