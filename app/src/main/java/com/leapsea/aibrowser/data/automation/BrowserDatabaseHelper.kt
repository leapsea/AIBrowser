package com.leapsea.aibrowser.data.automation

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.leapsea.aibrowser.domain.search.DefaultSearchEngines

class BrowserDatabaseHelper(
    context: Context,
    // androidTest 传入唯一库名以隔离仪器测试；生产调用保持默认名，不改变存储位置。
    // databaseName 不是产品配置项，不得从 Intent 或用户输入传入，避免打开非预期数据库。
    databaseName: String = DATABASE_NAME,
) : SQLiteOpenHelper(context, databaseName, null, DATABASE_VERSION) {

    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE rules (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                version INTEGER NOT NULL,
                enabled INTEGER NOT NULL,
                source_url TEXT,
                host_pattern TEXT NOT NULL,
                intent TEXT,
                steps_json TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE subscriptions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                url TEXT NOT NULL UNIQUE,
                public_key_pem TEXT NOT NULL,
                enabled INTEGER NOT NULL,
                last_sync INTEGER
            )
            """.trimIndent()
        )
        createBrowserTabGroupsTable(db)
        createBrowserTabsTable(db)
        createBookmarkNodesTable(db)
        createSearchEnginesTable(db)
        seedDemoRule(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // 首发前只维护一份完整基线；开发安装不在运行时尝试修补或转换旧表。
        throw IllegalStateException("不支持浏览器数据库升级：$oldVersion -> $newVersion，请清除应用数据")
    }

    private fun createBrowserTabsTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE browser_tabs (
                id TEXT PRIMARY KEY,
                group_id TEXT NOT NULL,
                url TEXT NOT NULL,
                title TEXT NOT NULL,
                position INTEGER NOT NULL,
                active INTEGER NOT NULL,
                desktop_mode INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    private fun createBrowserTabGroupsTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE browser_tab_groups (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                position INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    /**
     * 收藏使用单表自引用树，才能用一个 position 序列保留文件夹与书签混排。
     * parent_id=NULL 是虚拟根，不创建可被误删或误改名的根节点。
     * URL 唯一性仅对书签生效，文件夹的 NULL URL 不参与冲突。
     * 文件夹名在同父内按 BINARY 精确唯一，为 Chrome 合并提供稳定寻址键。
     * 父节点、节点类型、循环、级联删除与 32 层上限由 Repository
     * 在同一写事务中验证和执行，不把业务一致性隐藏在外键或触发器中。
     */
    private fun createBookmarkNodesTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE bookmark_nodes (
                id TEXT PRIMARY KEY NOT NULL CHECK(length(id) BETWEEN 1 AND 128),
                kind INTEGER NOT NULL CHECK(kind IN (0, 1)),
                parent_id TEXT,
                title TEXT NOT NULL,
                url TEXT,
                icon_path TEXT,
                position INTEGER NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                CHECK(parent_id IS NULL OR parent_id <> id),
                CHECK(
                    (kind = 0 AND url IS NULL AND icon_path IS NULL)
                    OR
                    (kind = 1 AND url IS NOT NULL AND length(trim(url)) > 0)
                )
            )
            """.trimIndent()
        )
        // 表达式索引把 NULL 父节点统一映射为虚拟根，使根层也受混合顺序唯一约束。
        db.execSQL(
            "CREATE UNIQUE INDEX bookmark_nodes_parent_position_uq " +
                "ON bookmark_nodes(IFNULL(parent_id, ''), position)"
        )
        // URL 全局唯一是产品契约；文件夹的 NULL URL 不参与约束。
        db.execSQL(
            "CREATE UNIQUE INDEX bookmark_nodes_url_uq " +
                "ON bookmark_nodes(url) WHERE kind = 1"
        )
        // 同一父目录下的文件夹名称精确匹配唯一，不同目录可同名。
        db.execSQL(
            "CREATE UNIQUE INDEX bookmark_nodes_folder_name_uq " +
                "ON bookmark_nodes(IFNULL(parent_id, ''), title) WHERE kind = 0"
        )
        db.execSQL(
            "CREATE INDEX bookmark_nodes_parent_order_idx " +
                "ON bookmark_nodes(parent_id, position)"
        )
    }

    private fun createSearchEnginesTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE search_engines (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                search_url_template TEXT NOT NULL,
                position INTEGER NOT NULL
            )
            """.trimIndent()
        )
        seedSearchEngines(db)
    }

    private fun seedSearchEngines(db: SQLiteDatabase) {
        DefaultSearchEngines.all.forEach { engine ->
            db.execSQL(
                """
                INSERT INTO search_engines(id, name, search_url_template, position)
                VALUES(?, ?, ?, ?)
                """.trimIndent(),
                arrayOf<Any?>(
                    engine.id,
                    engine.name,
                    engine.searchUrlTemplate,
                    engine.position,
                ),
            )
        }
    }

    private fun seedDemoRule(db: SQLiteDatabase) {
        db.execSQL(
            """
            INSERT INTO rules(id, name, version, enabled, source_url, host_pattern, intent, steps_json)
            VALUES(?, ?, 1, 1, NULL, ?, ?, ?)
            """.trimIndent(),
            arrayOf(
                "builtin-example-headline",
                "Example headline extraction demo",
                "example.com",
                "general",
                """[{"type":"wait","millis":1000},{"type":"extractText","selector":"h1","key":"headline"}]""",
            )
        )
    }

    companion object {
        private const val DATABASE_NAME = "ai_browser.db"
        private const val DATABASE_VERSION = 1
    }
}
