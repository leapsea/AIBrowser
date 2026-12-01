package com.leapsea.aibrowser.data.automation

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 用源码契约约束预发布 SQLite schema：该测试不依赖 Android 运行时，
 * 但能阻止兼容补列、外键或触发器重新混入完整 v1 基线。
 */
class BrowserDatabaseHelperSchemaContractTest {
    @Test
    fun `browser database is a complete version one baseline without compatibility sql`() {
        val relativePath = "java/com/leapsea/aibrowser/data/automation/BrowserDatabaseHelper.kt"
        val fromModule = File("src/main/$relativePath")
        val fromRepository = File("app/src/main/$relativePath")
        val source = when {
            fromModule.isFile -> fromModule
            fromRepository.isFile -> fromRepository
            else -> error("Could not find $relativePath")
        }.readText()

        // 当前字段必须直接出现在 onCreate，不能依赖打开后修补。
        assertTrue(source.contains("private const val DATABASE_VERSION = 1"))
        assertTrue(source.contains("group_id TEXT NOT NULL"))
        assertTrue(source.contains("desktop_mode INTEGER NOT NULL DEFAULT 0"))
        assertTrue(source.contains("CREATE TABLE bookmark_nodes"))
        assertTrue(source.contains("CREATE TABLE search_engines"))

        // 首发前开发数据通过清除应用数据重置，生产路径不保留任何自愈 SQL。
        assertFalse(source.contains("override fun onOpen"))
        assertFalse(source.contains("ALTER TABLE"))
        assertFalse(source.contains("DROP TABLE"))
        assertFalse(source.contains("automation_session"))
        // 父子一致性由 Repository 事务表达，禁止藏在数据库副作用中。
        assertFalse(source.contains("FOREIGN KEY"))
        assertFalse(source.contains("CREATE TRIGGER"))
    }
}
