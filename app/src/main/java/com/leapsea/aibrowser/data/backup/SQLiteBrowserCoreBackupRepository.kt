package com.leapsea.aibrowser.data.backup

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.leapsea.aibrowser.core.AppError
import com.leapsea.aibrowser.data.automation.BrowserDatabaseHelper
import com.leapsea.aibrowser.domain.backup.BrowserCoreBackup
import com.leapsea.aibrowser.domain.backup.BrowserCoreRollbackSnapshot
import com.leapsea.aibrowser.domain.backup.BrowserCoreBackupRepository
import com.leapsea.aibrowser.domain.bookmarks.BookmarkNode
import com.leapsea.aibrowser.domain.bookmarks.BookmarkNodeKind
import com.leapsea.aibrowser.domain.search.SearchEngine
import com.leapsea.aibrowser.domain.tabs.BrowserTabGroupRecord
import com.leapsea.aibrowser.domain.tabs.BrowserTabRecord

/**
 * 业务数据覆盖是一个 SQLite 事务：分组、Tab、收藏和搜索引擎不会只恢复一半。
 * 不使用外键或触发器，删除与写入顺序在此用例边界显式表达。
 */
class SQLiteBrowserCoreBackupRepository(
    private val databaseHelper: BrowserDatabaseHelper,
) : BrowserCoreBackupRepository {
    /**
     * 所有查询共用同一个 readableDatabase 快照，不使用多个 Repository 往返打开连接。
     * 返回前就剔除书签图标，使后续编码层不可能观察到该路径。
     */
    // 外部编码器只能得到已剔除本地路径的模型。
    override fun snapshot(): BrowserCoreBackup = readLocalSnapshot().core

    // 内存句柄与导出数据通道分开，即使编码器演进也不会序列化本机图标。
    override fun captureRollback(): BrowserCoreRollbackSnapshot = readLocalSnapshot()

    override fun restoreRollback(snapshot: BrowserCoreRollbackSnapshot) {
        // 句柄只能来自本仓储；外部可移植备份不能进入带路径的恢复通道。
        val local = requireNotNull(snapshot as? LocalSnapshot) { "BACKUP_ROLLBACK_HANDLE_INVALID" }
        replaceInternal(local.core, local.icons)
    }

    private data class LocalSnapshot(val core: BrowserCoreBackup, val icons: Map<String, String>) : BrowserCoreRollbackSnapshot

    private fun readLocalSnapshot(): LocalSnapshot = wrapStorage {
        val db = databaseHelper.readableDatabase
        // 同一连接对象本身不等于一致性快照；短事务保证四次查询看见同一提交版本。
        db.beginTransactionNonExclusive()
        try {
            // 图标引用与四张业务表来自同一事务版本，补偿不会拼接两个时点的数据。
            val bookmarks = queryBookmarks(db)
            LocalSnapshot(
                BrowserCoreBackup(queryGroups(db), queryTabs(db), bookmarks.map { it.copy(iconPath = null) }, querySearchEngines(db)),
                bookmarks.mapNotNull { node -> node.iconPath?.let { node.id to it } }.toMap(),
            ).also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
    }

    /**
     * 事务里不使用 INSERT OR REPLACE，避免隐式删除影响以后的表语义。
     * 任一 insertOrThrow 失败都会让 finally 回滚整份快照。
     */
    override fun replace(backup: BrowserCoreBackup) {
        require(backup.bookmarks.all { it.iconPath == null }) { "BACKUP_LOCAL_BOOKMARK_ICON_FORBIDDEN" }
        replaceInternal(backup, emptyMap())
    }

    private fun replaceInternal(backup: BrowserCoreBackup, localIcons: Map<String, String>) = wrapStorage {
        val db = databaseHelper.writableDatabase
        db.beginTransaction()
        try {
            // 无外键基线下仍以子后父、父先子后的顺序明确保持聚合一致性。
            db.delete(TABLE_TABS, null, null)
            db.delete(TABLE_GROUPS, null, null)
            db.delete(TABLE_BOOKMARKS, null, null)
            db.delete(TABLE_SEARCH_ENGINES, null, null)
            backup.groups.sortedBy(BrowserTabGroupRecord::position).forEach { group ->
                db.insertOrThrow(TABLE_GROUPS, null, groupValues(group))
            }
            backup.tabs.sortedWith(compareBy(BrowserTabRecord::groupId, BrowserTabRecord::position)).forEach { tab ->
                db.insertOrThrow(TABLE_TABS, null, tabValues(tab))
            }
            // 表无外键，但仍保留快照顺序；树结构的完整校验已在事务前完成。
            backup.bookmarks.forEach { node -> db.insertOrThrow(TABLE_BOOKMARKS, null, bookmarkValues(node, localIcons[node.id])) }
            backup.searchEngines.sortedBy(SearchEngine::position).forEach { engine ->
                db.insertOrThrow(TABLE_SEARCH_ENGINES, null, searchEngineValues(engine))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Group 顺序首先依赖 position，时间只是损坏数据下的稳定次序。 */
    private fun queryGroups(db: SQLiteDatabase): List<BrowserTabGroupRecord> = db.query(
        TABLE_GROUPS,
        arrayOf("id", "name", "position", "updated_at"),
        null,
        null,
        null,
        null,
        "position ASC, updated_at ASC",
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(BrowserTabGroupRecord(cursor.getString(0), cursor.getString(1), cursor.getInt(2), cursor.getLong(3)))
            }
        }
    }

    /** Tab 查询显式列出列集，避免数据库基线扩展后下标漂移。 */
    private fun queryTabs(db: SQLiteDatabase): List<BrowserTabRecord> = db.query(
        TABLE_TABS,
        arrayOf("id", "group_id", "url", "title", "position", "active", "desktop_mode", "updated_at"),
        null,
        null,
        null,
        null,
        "group_id ASC, position ASC, updated_at ASC",
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(
                    BrowserTabRecord(
                        cursor.getString(0),
                        cursor.getString(1),
                        cursor.getString(2),
                        cursor.getString(3),
                        cursor.getInt(4),
                        cursor.getInt(5) == 1,
                        cursor.getInt(6) == 1,
                        cursor.getLong(7),
                    )
                )
            }
        }
    }

    /**
     * 父节点和子节点的查询顺序不承担树校验，它只保证同层结果可重现。
     * 循环、孤儿和深度由纯领域策略在打开写事务前检查。
     */
    private fun queryBookmarks(db: SQLiteDatabase): List<BookmarkNode> = db.query(
        TABLE_BOOKMARKS,
        arrayOf("id", "kind", "parent_id", "title", "url", "icon_path", "position", "created_at", "updated_at"),
        null,
        null,
        null,
        null,
        "parent_id ASC, position ASC, id ASC",
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(
                    BookmarkNode(
                        id = cursor.getString(0),
                        kind = if (cursor.getInt(1) == KIND_FOLDER) BookmarkNodeKind.FOLDER else BookmarkNodeKind.BOOKMARK,
                        parentId = cursor.stringOrNull(2),
                        title = cursor.getString(3),
                        url = cursor.stringOrNull(4),
                        iconPath = cursor.stringOrNull(5),
                        position = cursor.getInt(6),
                        createdAtEpochMs = cursor.getLong(7),
                        updatedAtEpochMs = cursor.getLong(8),
                    )
                )
            }
        }
    }

    /** 引擎列表包含内置与自定义项，它们共用同一套位置序列。 */
    private fun querySearchEngines(db: SQLiteDatabase): List<SearchEngine> = db.query(
        TABLE_SEARCH_ENGINES,
        arrayOf("id", "name", "search_url_template", "position"),
        null,
        null,
        null,
        null,
        "position ASC, name COLLATE NOCASE ASC",
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(SearchEngine(cursor.getString(0), cursor.getString(1), cursor.getString(2), cursor.getInt(3)))
            }
        }
    }

    private fun groupValues(group: BrowserTabGroupRecord) = ContentValues().apply {
        put("id", group.id)
        put("name", group.name)
        put("position", group.position)
        put("updated_at", group.updatedAtEpochMs)
    }

    /** active 仍以 0/1 落库，唯一活跃项由写入前的领域校验保证。 */
    private fun tabValues(tab: BrowserTabRecord) = ContentValues().apply {
        put("id", tab.id)
        put("group_id", tab.groupId)
        put("url", tab.url)
        put("title", tab.title)
        put("position", tab.position)
        put("active", if (tab.active) 1 else 0)
        put("desktop_mode", if (tab.desktopMode) 1 else 0)
        put("updated_at", tab.updatedAtEpochMs)
    }

    private fun bookmarkValues(node: BookmarkNode, localIcon: String?) = ContentValues().apply {
        put("id", node.id)
        put("kind", if (node.kind == BookmarkNodeKind.FOLDER) KIND_FOLDER else KIND_BOOKMARK)
        putNullable("parent_id", node.parentId)
        put("title", node.title)
        putNullable("url", node.url)
        // 外部导入传空映射；仅本机回滚句柄可以恢复原图标引用，不复制缓存文件。
        putNullable("icon_path", localIcon)
        put("position", node.position)
        put("created_at", node.createdAtEpochMs)
        put("updated_at", node.updatedAtEpochMs)
    }

    private fun searchEngineValues(engine: SearchEngine) = ContentValues().apply {
        put("id", engine.id)
        put("name", engine.name)
        put("search_url_template", engine.searchUrlTemplate)
        put("position", engine.position)
    }

    /** SQLite NULL 与空字符串在父节点和 URL 契约中意义不同。 */
    private fun ContentValues.putNullable(key: String, value: String?) {
        if (value == null) putNull(key) else put(key, value)
    }

    private fun Cursor.stringOrNull(index: Int): String? = if (isNull(index)) null else getString(index)

    /** 上层只接收稳定 AppError.Storage，不暴露 SQLite 表名或原始 SQL 异常。 */
    private inline fun <T> wrapStorage(block: () -> T): T = try {
        block()
    } catch (error: AppError) {
        throw error
    } catch (error: Exception) {
        throw AppError.Storage("浏览器备份数据操作失败", error)
    }

    private companion object {
        const val TABLE_GROUPS = "browser_tab_groups"
        const val TABLE_TABS = "browser_tabs"
        const val TABLE_BOOKMARKS = "bookmark_nodes"
        const val TABLE_SEARCH_ENGINES = "search_engines"
        const val KIND_FOLDER = 0
        const val KIND_BOOKMARK = 1
    }
}
