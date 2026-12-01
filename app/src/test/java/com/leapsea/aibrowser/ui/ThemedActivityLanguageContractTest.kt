package com.leapsea.aibrowser.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ThemedActivityLanguageContractTest {
    @Test
    fun `resumed activity recreates when app language changes`() {
        val source = themedActivitySource()

        assertTrue(source.contains("private lateinit var appliedLanguage: AppLanguage"))
        assertTrue(source.contains("appliedLanguage = appGraph.appLanguageSettingsRepository.load()"))
        assertTrue(source.contains("appGraph.appLanguageSettingsRepository.load() != appliedLanguage"))
    }

    private fun themedActivitySource(): String {
        val candidates = listOf(
            File("src/main/java/com/leapsea/aibrowser/ui/theme/ThemedActivity.kt"),
            File("app/src/main/java/com/leapsea/aibrowser/ui/theme/ThemedActivity.kt"),
        )
        return candidates.firstOrNull(File::isFile)?.readText()
            ?: error("Could not locate ThemedActivity source from ${File(".").absolutePath}")
    }
}
