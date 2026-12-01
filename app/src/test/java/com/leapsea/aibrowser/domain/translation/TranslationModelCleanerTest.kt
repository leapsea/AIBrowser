package com.leapsea.aibrowser.domain.translation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 清除数据时逐个删除已下载模型，单个失败不中断其余删除。 */
class TranslationModelCleanerTest {
    @Test
    fun `deletes every downloaded model sequentially`() {
        val manager = FakeModelManager(setOf("zh", "ja"))
        var result: Result<Int>? = null
        TranslationModelCleaner(manager).deleteAll { result = it }
        // 按语种排序逐个删除，结果为成功删除的数量。
        assertEquals(listOf("ja", "zh"), manager.deleted)
        assertEquals(2, result?.getOrNull())
    }

    @Test
    fun `a failed deletion is reported but others continue`() {
        val manager = FakeModelManager(setOf("ja", "zh"), failing = setOf("ja"))
        var result: Result<Int>? = null
        TranslationModelCleaner(manager).deleteAll { result = it }
        // ja 失败后仍继续删除 zh，整体结果标记为失败。
        assertEquals(listOf("ja", "zh"), manager.deleted)
        assertTrue(result!!.isFailure)
    }

    @Test
    fun `nothing downloaded completes immediately`() {
        var result: Result<Int>? = null
        // 没有已下载模型时不发起任何删除。
        TranslationModelCleaner(FakeModelManager(emptySet())).deleteAll { result = it }
        assertEquals(0, result?.getOrNull())
    }

    // 同步回调的替身：查询返回固定集合，删除按 failing 决定成败并记录顺序。
    private class FakeModelManager(
        private val downloaded: Set<String>,
        private val failing: Set<String> = emptySet(),
    ) : TranslationModelManager {
        val deleted = mutableListOf<String>()

        override fun downloadedLanguageTags(callback: (Result<Set<String>>) -> Unit) = callback(Result.success(downloaded))

        override fun isDownloaded(languageTag: String, callback: (Result<Boolean>) -> Unit) =
            callback(Result.success(languageTag in downloaded))

        override fun download(languageTag: String, wifiOnly: Boolean, callback: (Result<Unit>) -> Unit) =
            callback(Result.success(Unit))

        override fun delete(languageTag: String, callback: (Result<Unit>) -> Unit) {
            deleted += languageTag
            callback(if (languageTag in failing) Result.failure(IllegalStateException("x")) else Result.success(Unit))
        }
    }
}
