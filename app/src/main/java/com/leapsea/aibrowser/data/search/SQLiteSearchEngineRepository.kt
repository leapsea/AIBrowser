package com.leapsea.aibrowser.data.search

import android.content.ContentValues
import com.leapsea.aibrowser.core.AppError
import com.leapsea.aibrowser.data.automation.BrowserDatabaseHelper
import com.leapsea.aibrowser.domain.search.SearchEngine
import com.leapsea.aibrowser.domain.search.SearchEngineOrderPolicy
import com.leapsea.aibrowser.domain.search.SearchEnginePolicy
import com.leapsea.aibrowser.domain.search.SearchEngineRepository
import java.util.UUID

class SQLiteSearchEngineRepository(
    private val databaseHelper: BrowserDatabaseHelper,
) : SearchEngineRepository {
    override fun list(): List<SearchEngine> = wrapStorage {
        databaseHelper.readableDatabase.query(
            TABLE,
            COLUMNS,
            null,
            null,
            null,
            null,
            "position ASC, name COLLATE NOCASE ASC",
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        SearchEngine(
                            id = cursor.getString(0),
                            name = cursor.getString(1),
                            searchUrlTemplate = cursor.getString(2),
                            position = cursor.getInt(3),
                        )
                    )
                }
            }
        }
    }

    override fun add(name: String, searchUrlTemplate: String): SearchEngine = wrapStorage {
        val validated = SearchEnginePolicy.validate(name, searchUrlTemplate)
        val engine = SearchEngine(
            id = UUID.randomUUID().toString(),
            name = validated.name,
            searchUrlTemplate = validated.searchUrlTemplate,
            position = nextPosition(),
        )
        val inserted = databaseHelper.writableDatabase.insert(TABLE, null, values(engine))
        if (inserted == -1L) throw AppError.Storage("无法新增搜索引擎")
        engine
    }

    override fun update(id: String, name: String, searchUrlTemplate: String): SearchEngine = wrapStorage {
        val current = findById(id) ?: throw AppError.InvalidInput("搜索引擎不存在")
        val validated = SearchEnginePolicy.validate(name, searchUrlTemplate)
        val updated = current.copy(
            name = validated.name,
            searchUrlTemplate = validated.searchUrlTemplate,
        )
        val affected = databaseHelper.writableDatabase.update(
            TABLE,
            values(updated),
            "id = ?",
            arrayOf(id),
        )
        if (affected != 1) throw AppError.Storage("无法更新搜索引擎")
        updated
    }

    override fun delete(id: String) = wrapStorage {
        databaseHelper.writableDatabase.delete(TABLE, "id = ?", arrayOf(id))
        Unit
    }

    override fun reorder(idsInDisplayOrder: List<String>) = wrapStorage {
        val database = databaseHelper.writableDatabase
        // 读取当前 ID 集和连续 position 写入必须属于同一事务，避免并发删除造成 TOCTOU。
        database.beginTransaction()
        try {
            // 不信任 UI 传来的 position；数据库内的完整集合才是排序请求的校验基线。
            val current = queryEngines(database)
            val orderedIds = SearchEngineOrderPolicy.orderedIds(current, idsInDisplayOrder)
            // 每个 ID 恰好更新一次；策略已经拒绝重复、缺失和未知 ID。
            orderedIds.forEachIndexed { position, id ->
                val affected = database.update(
                    TABLE,
                    ContentValues().apply { put("position", position) },
                    "id = ?",
                    arrayOf(id),
                )
                // 单条更新数异常说明集合在事务内被破坏，宁可回滚也不能留下稀疏 position。
                if (affected != 1) throw AppError.Storage("无法保存搜索引擎排序")
            }
            // 只有完整循环成功才提交，任一条目写失败将由 finally 自动回滚。
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    private fun queryEngines(database: android.database.sqlite.SQLiteDatabase): List<SearchEngine> = database.query(
        TABLE,
        COLUMNS,
        null,
        null,
        null,
        null,
        "position ASC, name COLLATE NOCASE ASC",
    ).use { cursor ->
        // 仅读取本事务连接上的列，避免跨连接可见性差异影响随后完整集合校验。
        buildList {
            while (cursor.moveToNext()) {
                // position 仍被读取以维持实体完整；集合校验本身不依赖其当前数值。
                add(SearchEngine(cursor.getString(0), cursor.getString(1), cursor.getString(2), cursor.getInt(3)))
            }
        }
    }

    private fun findById(id: String): SearchEngine? = databaseHelper.readableDatabase.query(
        TABLE,
        COLUMNS,
        "id = ?",
        arrayOf(id),
        null,
        null,
        null,
        "1",
    ).use { cursor ->
        if (!cursor.moveToFirst()) return@use null
        SearchEngine(
            id = cursor.getString(0),
            name = cursor.getString(1),
            searchUrlTemplate = cursor.getString(2),
            position = cursor.getInt(3),
        )
    }

    private fun nextPosition(): Int = databaseHelper.readableDatabase.rawQuery(
        "SELECT COALESCE(MAX(position), -1) + 1 FROM $TABLE",
        null,
    ).use { cursor ->
        cursor.moveToFirst()
        cursor.getInt(0)
    }

    private fun values(engine: SearchEngine) = ContentValues().apply {
        put("id", engine.id)
        put("name", engine.name)
        put("search_url_template", engine.searchUrlTemplate)
        put("position", engine.position)
    }

    private inline fun <T> wrapStorage(block: () -> T): T = try {
        block()
    } catch (error: AppError) {
        throw error
    } catch (error: Exception) {
        throw AppError.Storage("搜索引擎数据操作失败", error)
    }

    companion object {
        private const val TABLE = "search_engines"
        private val COLUMNS = arrayOf("id", "name", "search_url_template", "position")
    }
}
