package com.leapsea.aibrowser.domain.translation

import java.util.Locale

/**
 * 已下载翻译模型的磁盘占用。[perLanguageBytes] 只包含能确定归属的语种；
 * [totalBytes] 为 null 表示无法读取模型目录（界面不显示大小，其他功能不受影响）。
 */
data class TranslationModelStorageSizes(
    val perLanguageBytes: Map<String, Long> = emptyMap(),
    val totalBytes: Long? = null,
)

/** 读取模型占用的端口；实现会访问文件系统，只能在后台线程调用。 */
fun interface TranslationModelStorageInspector {
    fun sizes(downloadedLanguageTags: Set<String>): TranslationModelStorageSizes
}

/**
 * 把 ML Kit 模型目录下各子目录的大小归到语种上。
 *
 * ML Kit 未公开目录结构，这里只做保守匹配：目录名按非字母数字切分后，恰好包含一个已下载语种标签
 * 才计入该语种；同时匹配多个或一个都不匹配的目录只计入总量，避免把大小算到错误的语言上。
 * ML Kit 的模型是以英语为中转的语言对（下载地址形如 en_zh.zip），英语本身内置在 SDK 中；
 * 因此英语与另一语种同时出现时，大小归到另一语种。
 */
object TranslationModelStoragePolicy {
    fun attribute(directoryBytes: Map<String, Long>, downloadedLanguageTags: Set<String>): TranslationModelStorageSizes {
        val tags = downloadedLanguageTags.associateBy { it.lowercase(Locale.ROOT) }
        val perLanguage = mutableMapOf<String, Long>()
        directoryBytes.forEach { (name, bytes) ->
            val tokens = name.lowercase(Locale.ROOT).split(Regex("[^a-z0-9]+")).toSet()
            val matched = tags.keys.filter { it in tokens }
            // 语言对中的英语只是中转，另一侧才是这份模型对应的语种。
            val matches = if (matched.size > 1) matched.filter { it != PIVOT_LANGUAGE } else matched
            if (matches.size == 1) {
                val tag = tags.getValue(matches.single())
                perLanguage[tag] = (perLanguage[tag] ?: 0L) + bytes
            }
        }
        return TranslationModelStorageSizes(perLanguage, directoryBytes.values.sum())
    }

    private const val PIVOT_LANGUAGE = "en"
}
