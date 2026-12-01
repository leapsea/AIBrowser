package com.leapsea.aibrowser.data.search

import androidx.test.platform.app.InstrumentationRegistry
import com.leapsea.aibrowser.core.AppError
import com.leapsea.aibrowser.data.automation.BrowserDatabaseHelper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class SQLiteSearchEngineRepositoryInstrumentationTest {
    // 使用设备保护存储建立隔离数据库，绝不触碰用户正常浏览会话所在的凭据保护存储。
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext.createDeviceProtectedStorageContext()
    private lateinit var repository: SQLiteSearchEngineRepository

    @Before
    fun resetDatabase() {
        // 仅清理测试专用的设备保护存储，避免内置种子排序受此前仪器用例影响。
        context.deleteDatabase(DATABASE_NAME)
        repository = SQLiteSearchEngineRepository(BrowserDatabaseHelper(context))
    }

    @After
    fun cleanDatabase() {
        // 测试不应留下已重排的隔离数据库，后续仪器用例可继续获得固定种子集。
        context.deleteDatabase(DATABASE_NAME)
    }

    @Test
    fun reorderPersistsContinuousPositionsAfterRepositoryRestart() {
        // 先读取固定种子集，使期望顺序不依赖内置搜索引擎今后新增或删减。
        val original = repository.list()
        val expectedIds = original.map { it.id }.reversed()
        // 重启仓储模拟进程重建，验证读取到的是 SQLite 中连续写入的 position 而非内存顺序。
        repository.reorder(expectedIds)
        val reopened = SQLiteSearchEngineRepository(BrowserDatabaseHelper(context)).list()

        assertEquals(expectedIds, reopened.map { it.id })
        assertEquals(reopened.indices.toList(), reopened.map { it.position })
    }

    @Test
    fun invalidReorderKeepsOriginalPersistedOrder() {
        // 每个非法请求都从同一基线断言，避免前一个失败案例污染后一个案例的证据。
        val before = repository.list().map { it.id }
        // 重复、缺失和未知 ID 都在事务成功标记前失败，任一失败后顺序必须保持原样。
        listOf(
            listOf(before.first(), before.first()) + before.drop(2),
            before.dropLast(1),
            before.dropLast(1) + "unknown-engine",
        ).forEach { invalidIds ->
            // 只有领域校验错误属于预期，其他错误将让测试直接失败而不是被吞掉。
            try {
                repository.reorder(invalidIds)
                fail("Expected invalid reorder to fail: $invalidIds")
            } catch (_: AppError.InvalidInput) {
                assertEquals(before, repository.list().map { it.id })
            }
        }
    }

    private companion object {
        // BrowserDatabaseHelper 的数据库名为固定内部实现；测试在每次使用前后显式清理它。
        const val DATABASE_NAME = "ai_browser.db"
    }
}
