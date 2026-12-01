package com.leapsea.aibrowser.domain.translation

import java.util.Locale

/** 页面脚本只返回有界文本样本和声明标签，不把 DOM、Cookie 或页面对象传出 WebView。 */
data class PageLanguageProbe(
    val declaredLanguageTag: String?,
    val visibleTextSample: String,
)

/** 端侧语言识别端口；实现必须只在用户明确触发网页翻译后调用。 */
interface PageLanguageIdentifier {
    fun identify(text: String, callback: (Result<String>) -> Unit)
}

/** 将网页声明和识别结果收敛为 Translate 支持的基础语言标签。 */
object PageLanguageResolutionPolicy {
    const val UNDETERMINED_LANGUAGE_TAG = "und"

    fun normalizeSupportedTag(languageTag: String?, supportedTags: Set<String>): String? {
        val raw = languageTag?.trim()?.replace('_', '-')?.takeIf(String::isNotBlank) ?: return null
        if (raw.equals(UNDETERMINED_LANGUAGE_TAG, ignoreCase = true)) return null
        // Translate 模型按基础语种落盘，网页常见的 en-US、zh-Hans 需归一到 en、zh。
        val baseTag = Locale.forLanguageTag(raw).language.lowercase(Locale.ROOT)
        return baseTag.takeIf { it.isNotBlank() && it in supportedTags }
    }
}
