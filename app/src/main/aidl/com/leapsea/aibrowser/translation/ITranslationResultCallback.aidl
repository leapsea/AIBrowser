package com.leapsea.aibrowser.translation;

/** 单次翻译进程调用的最小结果合同；value 只承载布尔值或译文。 */
interface ITranslationResultCallback {
    void onSuccess(String value);
    void onFailure(String errorCode);
}
