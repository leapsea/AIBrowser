package com.leapsea.aibrowser.data.bookmarks

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import com.leapsea.aibrowser.core.AppError
import com.leapsea.aibrowser.data.automation.BrowserDatabaseHelper
import com.leapsea.aibrowser.domain.bookmarks.BookmarkDraft
import com.leapsea.aibrowser.domain.bookmarks.BookmarkEntryDraft
import com.leapsea.aibrowser.domain.bookmarks.BookmarkNodeKind
import com.leapsea.aibrowser.domain.bookmarks.BookmarkTreeDraft
import com.leapsea.aibrowser.domain.bookmarks.FolderDraft
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.UUID

/**
 * 真实 Android SQLite 回归集：覆盖完整 v1 基线及树形仓储的约束和事务边界。
 * 每个用例只操作 UUID 临时库；清理逻辑绝不指向生产库 ai_browser.db 或清除应用数据。
 */
class SQLiteBookmarkRepositoryInstrumentationTest {
    // 使用 targetContext 才能运行真实 BrowserDatabaseHelper；随机库名负责与用户主库隔离。
    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private lateinit var databaseName: String
    private lateinit var helper: BrowserDatabaseHelper
    private lateinit var repository: SQLiteBookmarkRepository

    @Before
    fun createIsolatedDatabase() {
        databaseName = "bookmark-instrumentation-${UUID.randomUUID()}.db"
        // 名称由本测试刚生成，删除仅消除本用例残留的 WAL/SHM 与主库文件。
        context.deleteDatabase(databaseName)
        // 默认构造器仍指向生产名；显式传参是本测试最关键的数据隔离边界。
        helper = BrowserDatabaseHelper(context, databaseName)
        repository = SQLiteBookmarkRepository(helper)
    }

    @After
    fun deleteIsolatedDatabase() {
        // 关闭后再删除，保证下一例不会意外复用连接持有的缓存页或 WAL 文件。
        if (::helper.isInitialized) helper.close()
        if (::databaseName.isInitialized) context.deleteDatabase(databaseName)
    }

    @Test
    fun createsCompleteVersionOneBaselineWithoutDatabaseRelations() {
        val db = helper.writableDatabase

        assertEquals(1, db.version)
        // 六个当前业务表必须由同一次 onCreate 完整建立。
        listOf(
            "rules", "subscriptions", "browser_tab_groups", "browser_tabs", "bookmark_nodes", "search_engines",
        ).forEach { table -> assertTrue("Missing baseline table $table", tableExists(db, table)) }
        assertFalse(tableExists(db, "bookmarks"))
        assertFalse(tableExists(db, "automation_session"))
        assertEquals(0, countRows(db, "bookmark_nodes"))
        assertTrue(countRows(db, "rules") > 0)
        assertTrue(countRows(db, "search_engines") > 0)

        val tabColumns = columnNames(db, "browser_tabs")
        assertTrue(tabColumns.containsAll(setOf("group_id", "desktop_mode")))
        val bookmarkColumns = columnNames(db, "bookmark_nodes")
        assertTrue(bookmarkColumns.containsAll(setOf("kind", "parent_id", "position")))
        // 生产 schema 无外键和触发器；父子校验与递归删除只由 Repository 事务执行。
        assertFalse(hasRows(db, "PRAGMA foreign_key_list(browser_tabs)"))
        assertFalse(hasRows(db, "PRAGMA foreign_key_list(bookmark_nodes)"))
        assertEquals(0, countRowsByType(db, "trigger"))

        val folder = repository.createFolder(null, "survives-reopen")
        repository.createBookmark(folder.id, "https://baseline.invalid", "baseline")
        helper.close()
        helper = BrowserDatabaseHelper(context, databaseName)
        repository = SQLiteBookmarkRepository(helper)
        // 重开只使用基线 schema，不经 onOpen 修补也能保留完整父子数据。
        assertEquals(listOf("survives-reopen"), repository.listChildren().map { it.title })
        assertEquals(folder.id, repository.findByUrl("https://baseline.invalid")!!.parentId)
    }

    @Test
    fun folderNamesAndBookmarkUrlsFollowTheirDistinctUniquenessScopes() {
        val first = repository.createFolder(null, "same-name")
        // 同父同名会让导入路径不再唯一，因此必须明确拒绝而非猜测复用对象。
        // 业务预检与 SQLite 条件唯一索引必须给出相同结果，才不会出现只在并发时的差异。
        expectInvalidInput { repository.createFolder(null, "same-name") }
        val otherParent = repository.createFolder(null, "other-parent")
        // 同名目录允许分支复用，才能无损表达 Chrome 中常见的按项目分类结构。
        val second = repository.createFolder(otherParent.id, "same-name")

        val manual = repository.createBookmark(second.id, "https://manual.invalid/page", "manual")
        // 管理页手动新建必须直接归属当前目录，不能先落根层再依赖第二次移动修正。
        assertEquals(second.id, manual.parentId)
        expectInvalidInput {
            repository.createBookmark(null, "https://manual.invalid/page", "duplicate manual")
        }

        // URL 在所有目录中唯一；目录名称仅要求同一个父目录中唯一。
        repository.save("https://unique.invalid/page", "first")
        val bookmark = repository.findByUrl("https://unique.invalid/page")!!
        repository.moveNode(bookmark.id, first.id)
        val merge = repository.mergeTree(
            second.id,
            BookmarkTreeDraft(listOf(BookmarkDraft("https://unique.invalid/page", "duplicate"))),
        )
        // 合并的重复 URL 应被报告且保留原节点，不能静默覆盖用户现有目录归属。
        assertEquals(1, merge.skippedDuplicateUrls)
        assertNotNull(repository.getNode(first.id))
        assertNotNull(repository.getNode(second.id))
        assertEquals(first.id, repository.findByUrl("https://unique.invalid/page")!!.parentId)
    }

    @Test
    fun rejectsBookmarkAsParentAndThirtyThirdFolderLevel() {
        val bookmark = repository.save("https://parent.invalid", "leaf")
        // 父子约束既防 UI 误操作，也防直接调用仓储造成不可遍历的树。
        expectInvalidInput { repository.createFolder(bookmark.id, "not-allowed") }

        var parentId: String? = null
        repeat(32) { depth -> parentId = repository.createFolder(parentId, "depth-$depth").id }
        // 32 是上限，继续创建目录会形成第 33 层，必须在持久化前被拒绝。
        expectInvalidInput { repository.createFolder(parentId, "depth-33") }
        // 拒绝后既有 32 层必须完整保留，不能用清理策略掩盖越界尝试。
        assertEquals(32, repository.snapshotTree().nodes.count { it.kind == BookmarkNodeKind.FOLDER })
    }

    @Test
    fun movingFolderIntoItsDescendantIsRejectedWithoutChangingTree() {
        val ancestor = repository.createFolder(null, "ancestor")
        val child = repository.createFolder(ancestor.id, "child")

        // 若允许该移动，父 ID 仍然非空却会让深度优先导出无限递归。
        // 失败后同时断言父子两端，避免仅回滚其中一条 UPDATE 的假阳性。
        expectInvalidInput { repository.moveNode(ancestor.id, child.id) }
        assertNull(repository.getNode(ancestor.id)!!.parentId)
        assertEquals(ancestor.id, repository.getNode(child.id)!!.parentId)
    }

    @Test
    fun recursiveDeleteCountsCascadeAndMoveCompactsSourceOrder() {
        val first = repository.save("https://order.invalid/first", "first")
        val middle = repository.save("https://order.invalid/middle", "middle")
        val last = repository.save("https://order.invalid/last", "last")
        val destination = repository.createFolder(null, "destination")

        // 移动书签而不是复制，测试同时防止旧节点残留在源目录。
        repository.moveNode(middle.id, destination.id)
        // 源目录删除中间项后必须连续重编号，避免后续追加产生不可见排序空洞。
        assertEquals(listOf(first.id, last.id, destination.id), repository.listChildren().map { it.id })
        assertEquals(listOf(0, 1, 2), repository.listChildren().map { it.position })
        assertEquals(listOf(middle.id), repository.listChildren(destination.id).map { it.id })

        val nested = repository.createFolder(destination.id, "nested")
        repository.save("https://delete.invalid/leaf", "leaf")
        val rootLeaf = repository.findByUrl("https://delete.invalid/leaf")!!
        repository.moveNode(rootLeaf.id, nested.id)
        // 删除结果分别披露目录与书签影响范围，确认弹框可据此给出真实风险提示。
        val deleted = repository.deleteFolderRecursively(destination.id)
        assertEquals(2, deleted.deletedFolders)
        assertEquals(2, deleted.deletedBookmarks)
        assertNull(repository.getNode(destination.id))
        assertNull(repository.getNode(nested.id))
        // 删除父目录后根层兄弟仍要保持连续位置，不留下上次移动的临时状态。
        assertEquals(listOf(first.id, last.id), repository.listChildren().map { it.id })
        assertEquals(listOf(0, 1), repository.listChildren().map { it.position })
    }

    @Test
    fun reorderChildrenPersistsMixedSiblingOrderAndRejectsIncompleteInput() {
        val first = repository.save("https://reorder.invalid/first", "first")
        val folder = repository.createFolder(null, "folder")
        val last = repository.save("https://reorder.invalid/last", "last")

        repository.reorderChildren(null, listOf(folder.id, last.id, first.id))

        // 文件夹与收藏共用一条连续 position 序列，重排不能暗中恢复“目录优先”。
        assertEquals(listOf(folder.id, last.id, first.id), repository.listChildren().map { it.id })
        assertEquals(listOf(0, 1, 2), repository.listChildren().map { it.position })
        expectInvalidInput { repository.reorderChildren(null, listOf(folder.id, first.id)) }
        // 无效请求在首个临时位置写入前失败，原顺序必须完整保留。
        assertEquals(listOf(folder.id, last.id, first.id), repository.listChildren().map { it.id })
    }

    @Test
    fun mergeReportsDuplicateUrlsAndRollsBackWholeBatchOnSQLiteFailure() {
        repository.save("https://existing.invalid", "existing")
        val result = repository.mergeTree(
            null,
            BookmarkTreeDraft(
                listOf(
                    FolderDraft("imported", listOf(BookmarkDraft("https://new.invalid", "new"))),
                    BookmarkDraft("https://existing.invalid", "duplicate"),
                ),
            ),
        )
        // 成功批次的分类计数是导入结果文案的事实来源，不能仅按总节点数猜测。
        assertEquals(1, result.importedFolders)
        assertEquals(1, result.importedBookmarks)
        assertEquals(1, result.skippedDuplicateUrls)

        // 触发器模拟第二条写入失败；先插入的目录也必须由同一事务一并回滚。
        // 这个故障点位于父节点成功写入之后，能真正验证“半棵树不可见”。
        helper.writableDatabase.execSQL(
            """
            CREATE TRIGGER fail_bookmark_import
            BEFORE INSERT ON bookmark_nodes
            WHEN NEW.url = 'https://abort.invalid'
            BEGIN SELECT RAISE(ABORT, 'forced_import_failure'); END
            """.trimIndent(),
        )
        expectStorage {
            repository.mergeTree(
                null,
                BookmarkTreeDraft(
                    listOf(FolderDraft("must-rollback", listOf(BookmarkDraft("https://abort.invalid", "abort")))),
                ),
            )
        }
        // 失败目录不可见，证明 begin/endTransaction 覆盖了父目录和子书签两次写入。
        assertTrue(repository.listChildren().none { it.title == "must-rollback" })
        assertNull(repository.findByUrl("https://abort.invalid"))
        assertEquals("existing", repository.findByUrl("https://existing.invalid")!!.title)
    }

    @Test
    fun directMergeRejectsUnsafeUrlsAndKeepsTreeConsistent() {
        // 合法与非法条目放在同一批，验证安全跳过不会误中止可提交的合法子树。
        val result = repository.mergeTree(
            null,
            BookmarkTreeDraft(
                listOf(
                    FolderDraft(
                        "direct-merge",
                        listOf(
                            BookmarkDraft("javascript:alert(1)", "script"),
                            BookmarkDraft("https:///missing-host", "hostless"),
                            BookmarkDraft("https://control.invalid/line\nbreak", "control"),
                            BookmarkDraft("https://trusted.invalid@evil.invalid/path", "userinfo"),
                            BookmarkDraft("  HTTPS://Valid.Invalid/a%2Fb  ", "valid"),
                        ),
                    ),
                ),
            ),
        )

        // 直接调用不经 Codec，四种安全边界仍必须统一进入非法计数。
        assertEquals(1, result.importedFolders)
        assertEquals(1, result.importedBookmarks)
        assertEquals(4, result.skippedInvalidEntries)
        // 目录内只允许一个子节点，同时证明四个拒绝项没有以隐藏行形式入库。
        val folder = repository.listChildren().single { it.title == "direct-merge" }
        val stored = repository.listChildren(folder.id).single()
        // 合法 URL 只移除首尾空白，协议大小写和百分号转义不被存储层改写。
        assertEquals("HTTPS://Valid.Invalid/a%2Fb", stored.url)
        // 兼容平面视图也只能暴露合法项，否则首页仍可绕过树列表打开非安全 URL。
        assertEquals(listOf("HTTPS://Valid.Invalid/a%2Fb"), repository.listBookmarks().map { it.url })
        // 通过公开树查询核对真实父 ID，不依赖已移除的数据库外键自证。
        assertEquals(folder.id, stored.parentId)
        assertEquals(setOf(folder.id, stored.id), repository.snapshotTree().nodes.map { it.id }.toSet())
    }

    private fun tableExists(db: SQLiteDatabase, name: String): Boolean = db.rawQuery(
        "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
        arrayOf(name),
    ).use { it.moveToFirst() }

    private fun countRows(db: SQLiteDatabase, table: String): Int =
        // 表名只来自本测试常量调用点，未把用户输入拼入 SQL。
        db.rawQuery("SELECT COUNT(*) FROM $table", null).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }

    private fun columnNames(db: SQLiteDatabase, table: String): Set<String> =
        db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            buildSet { while (cursor.moveToNext()) add(cursor.getString(nameIndex)) }
        }

    private fun hasRows(db: SQLiteDatabase, sql: String): Boolean =
        db.rawQuery(sql, null).use { cursor -> cursor.moveToFirst() }

    private fun countRowsByType(db: SQLiteDatabase, type: String): Int = db.rawQuery(
        "SELECT COUNT(*) FROM sqlite_master WHERE type = ?",
        arrayOf(type),
    ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }

    private fun expectInvalidInput(block: () -> Unit) = expectError(AppError.InvalidInput::class.java, block)

    private fun expectStorage(block: () -> Unit) = expectError(AppError.Storage::class.java, block)

    private fun expectError(expected: Class<out AppError>, block: () -> Unit) {
        try {
            block()
            // 到达此处说明拒绝路径被悄悄放行，必须让测试显式失败。
            fail("Expected ${expected.simpleName}")
        } catch (error: AppError) {
            // 仓储会隐藏底层 SQLite 文本；仍需核对其分类没有被过度泛化。
            // 只捕获 AppError 使断言失败或运行时缺陷继续冒泡，不会被辅助函数误当成预期拒绝。
            assertTrue("Expected ${expected.simpleName} but was ${error::class.java.simpleName}", expected.isInstance(error))
        }
    }
}
