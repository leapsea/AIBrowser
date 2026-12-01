package com.leapsea.aibrowser.download

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WorkManagerReleaseKeepRuleTest {
    @Test
    fun `release keeps reflective Room database constructors`() {
        val rules = projectFile("proguard-rules.pro").readText()

        assertTrue(rules.contains("-keepclassmembers class * extends androidx.room.RoomDatabase"))
        assertTrue(rules.contains("public <init>();"))
    }

    private fun projectFile(path: String): File {
        val module = File(path)
        val repository = File("app/$path")
        return when {
            module.isFile -> module
            repository.isFile -> repository
            else -> error("Missing $path")
        }
    }
}
