package com.leapsea.aibrowser.domain.localization

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppLanguageTest {
    @Test
    fun `stable storage keys restore every supported language`() {
        AppLanguage.entries.forEach { language ->
            assertEquals(language, AppLanguage.fromStorageKey(language.storageKey))
        }
    }

    @Test
    fun `missing or unknown values follow the system`() {
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromStorageKey(null))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromStorageKey("unsupported"))
        assertNull(AppLanguage.SYSTEM.languageTag)
    }

    @Test
    fun `fixed choices expose explicit locale tags`() {
        assertEquals("zh-CN", AppLanguage.SIMPLIFIED_CHINESE.languageTag)
        assertEquals("en", AppLanguage.ENGLISH.languageTag)
    }

    @Test
    fun `system choice resolves only bundled languages in locale priority order`() {
        assertEquals(
            "en",
            AppLanguage.SYSTEM.resolvedSupportedLanguageTag(listOf("ja-JP", "en-US", "zh-CN")),
        )
        assertEquals(
            "zh-CN",
            AppLanguage.SYSTEM.resolvedSupportedLanguageTag(listOf("fr-FR", "de-DE")),
        )
        assertEquals(
            "zh-CN",
            AppLanguage.SYSTEM.resolvedSupportedLanguageTag(emptyList()),
        )
    }
}
