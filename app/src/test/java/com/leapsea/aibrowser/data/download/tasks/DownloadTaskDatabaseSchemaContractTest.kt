package com.leapsea.aibrowser.data.download.tasks

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 主机契约在无 Android SQLite 的 JVM 环境约束下载库基线，
 * 防止旧密文字段、打开自愈或升级 SQL 在后续改动中回流。
 */
class DownloadTaskDatabaseSchemaContractTest {
    @Test
    fun `download database is a complete version one baseline`() {
        val relativePath = "java/com/leapsea/aibrowser/data/download/tasks/DownloadTaskDatabase.kt"
        val fromModule = File("src/main/$relativePath")
        val fromRepository = File("app/src/main/$relativePath")
        val source = when {
            fromModule.isFile -> fromModule
            fromRepository.isFile -> fromRepository
            else -> error("Could not find $relativePath")
        }.readText()

        // 执行必需载荷直接位于 onCreate，且不允许产生半初始化任务。
        assertTrue(source.contains("const val VERSION = 1"))
        assertTrue(source.contains("url TEXT NOT NULL"))
        assertTrue(source.contains("destination_uri TEXT NOT NULL"))
        assertTrue(source.contains("request_headers TEXT NOT NULL DEFAULT '{}'"))
        assertTrue(source.contains("parallel_connections INTEGER NOT NULL DEFAULT 2"))

        // 首发基线不需要任何历史列、解密载体或运行时补表路径。
        assertFalse(source.contains("url_cipher"))
        assertFalse(source.contains("destination_cipher"))
        assertFalse(source.contains("ALTER TABLE"))
        assertFalse(source.contains("override fun onOpen"))
    }
}
