package com.leapsea.aibrowser.domain.translation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 模型目录大小只归到能唯一确定的语种上，其余只计入总量。 */
class TranslationModelStoragePolicyTest {
    @Test
    fun `directories naming exactly one downloaded tag are attributed to it`() {
        val sizes = TranslationModelStoragePolicy.attribute(
            mapOf("TRANSLATE_zh" to 30L, "translate-ja-v2" to 20L, "shared" to 5L),
            setOf("zh", "ja"),
        )
        assertEquals(mapOf("zh" to 30L, "ja" to 20L), sizes.perLanguageBytes)
        // 无法归属的目录仍计入总量。
        assertEquals(55L, sizes.totalBytes)
    }

    @Test
    fun `ambiguous directories are not attributed to any language`() {
        // 同时包含两个已下载语种的目录不能确定归属，只计入总量。
        val sizes = TranslationModelStoragePolicy.attribute(mapOf("zh_ja_pair" to 40L), setOf("zh", "ja"))
        assertEquals(emptyMap<String, Long>(), sizes.perLanguageBytes)
        assertEquals(40L, sizes.totalBytes)
    }

    @Test
    fun `english pivot in a language pair is attributed to the other language`() {
        // ML Kit 的中文模型是 en_zh 语言对，英语内置且也被列为已下载，大小应归到中文。
        val sizes = TranslationModelStoragePolicy.attribute(mapOf("en_zh" to 30L), setOf("en", "zh"))
        assertEquals(mapOf("zh" to 30L), sizes.perLanguageBytes)
    }

    @Test
    fun `substring matches do not count`() {
        // "zhang" 中的 zh 不是独立片段，不能误判为中文模型。
        val sizes = TranslationModelStoragePolicy.attribute(mapOf("zhang" to 10L), setOf("zh"))
        assertNull(sizes.perLanguageBytes["zh"])
    }
}
