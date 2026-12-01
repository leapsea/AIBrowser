package com.leapsea.aibrowser.data.tabs

import androidx.test.platform.app.InstrumentationRegistry
import com.leapsea.aibrowser.core.AppError
import com.leapsea.aibrowser.data.automation.BrowserDatabaseHelper
import com.leapsea.aibrowser.domain.tabs.BrowserTabGroupRecord
import com.leapsea.aibrowser.domain.tabs.BrowserTabRecord
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * 使用真实 Android SQLite 验证 Group 父记录的保存、引用与删除约束。
 * 测试数据库位于设备保护存储，与用户浏览会话使用的凭据保护存储隔离。
 * 每个用例前后删除隔离数据库，避免用例顺序影响 Repository 事务和种子状态。
 */
class SQLiteBrowserTabRepositoryInstrumentationTest {
    // 与普通存储分区隔离后，测试即使失败也不会删除真实 Tab、收藏或规则数据库。
    private val context
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext
            .createDeviceProtectedStorageContext()

    private lateinit var databaseHelper: BrowserDatabaseHelper
    private lateinit var repository: SQLiteBrowserTabRepository

    @Before
    fun resetDatabase() {
        // 固定数据库名由 BrowserDatabaseHelper 所有；设备保护存储使删除操作不触碰正常会话。
        context.deleteDatabase(DATABASE_NAME)
        databaseHelper = BrowserDatabaseHelper(context)
        repository = SQLiteBrowserTabRepository(databaseHelper)
    }

    @After
    fun cleanDatabase() {
        // 先关闭连接再删除文件，避免 WAL/SHM 残留影响下一次真实 SQLite 验证。
        if (::databaseHelper.isInitialized) databaseHelper.close()
        context.deleteDatabase(DATABASE_NAME)
    }

    @Test
    fun updatingExistingGroupMetadataKeepsAllChildTabs() {
        seedGroupWithTwoTabs()

        // rename 与 position 重排共用 saveGroup；一次更新同时覆盖两种历史丢 Tab 入口。
        repository.saveGroup(group(name = "Renamed group", position = 7, updatedAt = 200L))

        // 重新走 Repository 查询而非复用入参，断言实际提交后的父子记录。
        val storedGroup = repository.listGroups().single { it.id == GROUP_ID }
        val storedTabs = repository.listTabs().filter { it.groupId == GROUP_ID }
        assertEquals("Renamed group", storedGroup.name)
        assertEquals(7, storedGroup.position)
        // URL 与 Tab ID 都必须保留，证明父行更新没有被误实现为 delete/insert。
        assertEquals(listOf(FIRST_TAB_ID, SECOND_TAB_ID), storedTabs.map { it.id })
        assertEquals(listOf(FIRST_URL, SECOND_URL), storedTabs.map { it.url })
    }

    @Test
    fun deletingNonEmptyGroupFailsAndPreservesGroupAndTabs() {
        seedGroupWithTwoTabs()

        // 非空判断必须由同一 SQLite 写事务完成，上层内存状态不能授权级联删除。
        try {
            repository.deleteGroup(GROUP_ID)
            fail("Expected deleting a non-empty group to fail")
        } catch (_: AppError.Storage) {
            // 明确异常会阻断 TabSessionManager 随后的 Profile 删除回调。
        }

        // 失败事务必须同时保留父记录和全部子记录，不能只阻止 Profile 回调。
        assertTrue(repository.listGroups().any { it.id == GROUP_ID })
        assertEquals(2, repository.listTabs().count { it.groupId == GROUP_ID })
    }

    @Test
    fun deletingEmptyOrMissingGroupIsIdempotent() {
        repository.saveGroup(group(name = "Empty group", position = 0, updatedAt = 100L))

        repository.deleteGroup(GROUP_ID)
        // 第二次调用模拟崩溃后重复清理；父记录不存在应保持幂等成功。
        repository.deleteGroup(GROUP_ID)

        assertTrue(repository.listGroups().none { it.id == GROUP_ID })
        assertTrue(repository.listTabs().none { it.groupId == GROUP_ID })
    }

    @Test
    fun savingTabWithoutExistingGroupIsRejected() {
        try {
            repository.saveTab(tab(FIRST_TAB_ID, FIRST_URL, position = 0, active = true))
            fail("Expected missing tab group to be rejected")
        } catch (_: AppError.InvalidInput) {
            // Repository 在同一写事务校验父记录，不依赖 schema 外键。
        }

        assertTrue(repository.listTabs().isEmpty())
    }

    @Test
    fun failedMoveKeepsBothGroupsAndCurrentSelection() {
        seedGroupWithTwoTabs()
        // 保存仓储读取值作为基线，避免拿入参误充已提交状态。
        val before = repository.listTabs()
        try {
            // 不存在的目标组必须在任何位置更新之前拒绝。
            repository.applyTabOrder(before.map { it.copy(groupId = "missing") })
            fail("Missing target group must reject the whole order")
        } catch (_: AppError.Storage) { }
        // 失败后两组元数据完全不变，源会话仍有可恢复的数据。
        assertEquals(before, repository.listTabs())
        try {
            // 选择失效 ID 不能清掉原 active，否则冷启动会选择错误页面。
            repository.setActiveTab("missing")
            fail("Unknown selection must not clear the active tab")
        } catch (_: AppError.Storage) { }
        assertEquals(FIRST_TAB_ID, repository.listTabs().single { it.active }.id)
    }

    @Test
    fun outerRollbackRestoresEveryPositionInTheMove() {
        seedGroupWithTwoTabs()
        val before = repository.listTabs()
        // 借外层事务模拟提交未完成的故障，不引入测试触发器或真实设备业务写入。
        val db = databaseHelper.writableDatabase
        db.beginTransaction()
        try {
            repository.applyTabOrder(before.reversed().mapIndexed { index, tab -> tab.copy(position = index) })
            assertEquals(SECOND_TAB_ID, repository.listTabs().first().id)
            // 故意不提交外层事务，验证批量更新没有独立提交某一行。
        } finally { db.endTransaction() }
        assertEquals(before, repository.listTabs())
    }

    private fun seedGroupWithTwoTabs() {
        repository.saveGroup(group(name = "Original group", position = 0, updatedAt = 100L))
        // 两个子行使父记录更新回归具有可见结果，也验证顺序与 URL 均未被重建。
        repository.saveTab(tab(FIRST_TAB_ID, FIRST_URL, position = 0, active = true))
        repository.saveTab(tab(SECOND_TAB_ID, SECOND_URL, position = 1, active = false))
    }

    // 父记录 ID 固定，确保第二次 saveGroup 必定命中 UPDATE 分支而不是新建分支。
    private fun group(name: String, position: Int, updatedAt: Long) = BrowserTabGroupRecord(
        id = GROUP_ID,
        name = name,
        position = position,
        updatedAtEpochMs = updatedAt,
    )

    // 子记录使用同一 groupId，直接验证 Repository 的父子引用契约。
    private fun tab(id: String, url: String, position: Int, active: Boolean) = BrowserTabRecord(
        id = id,
        groupId = GROUP_ID,
        url = url,
        title = id,
        position = position,
        active = active,
        desktopMode = false,
        updatedAtEpochMs = 100L + position,
    )

    private companion object {
        // 测试上下文独立，但固定名称仍与 BrowserDatabaseHelper 的内部配置保持一致。
        const val DATABASE_NAME = "ai_browser.db"
        const val GROUP_ID = "group-under-test"
        const val FIRST_TAB_ID = "first-tab"
        const val SECOND_TAB_ID = "second-tab"
        const val FIRST_URL = "https://first.invalid/session"
        const val SECOND_URL = "https://second.invalid/session"
    }
}
