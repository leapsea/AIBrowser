package com.leapsea.aibrowser.data.tabs

import android.content.ContentValues
import com.leapsea.aibrowser.core.AppError
import com.leapsea.aibrowser.data.automation.BrowserDatabaseHelper
import com.leapsea.aibrowser.domain.tabs.BrowserTabGroupRecord
import com.leapsea.aibrowser.domain.tabs.BrowserTabPageMetadata
import com.leapsea.aibrowser.domain.tabs.BrowserTabRecord
import com.leapsea.aibrowser.domain.tabs.BrowserTabRepository

class SQLiteBrowserTabRepository(
    private val databaseHelper: BrowserDatabaseHelper,
) : BrowserTabRepository {
    override fun listGroups(): List<BrowserTabGroupRecord> = wrapStorage {
        databaseHelper.readableDatabase.query(
            "browser_tab_groups",
            GROUP_COLUMNS,
            null,
            null,
            null,
            null,
            "position ASC, updated_at ASC",
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        BrowserTabGroupRecord(
                            id = cursor.getString(0),
                            name = cursor.getString(1),
                            position = cursor.getInt(2),
                            updatedAtEpochMs = cursor.getLong(3),
                        )
                    )
                }
            }
        }
    }

    override fun listTabs(): List<BrowserTabRecord> = wrapStorage {
        databaseHelper.readableDatabase.query(
            "browser_tabs",
            COLUMNS,
            null,
            null,
            null,
            null,
            "position ASC, updated_at ASC",
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        BrowserTabRecord(
                            id = cursor.getString(0),
                            groupId = cursor.getString(1),
                            url = cursor.getString(2),
                            title = cursor.getString(3),
                            position = cursor.getInt(4),
                            active = cursor.getInt(5) == 1,
                            desktopMode = cursor.getInt(6) == 1,
                            updatedAtEpochMs = cursor.getLong(7),
                        )
                    )
                }
            }
        }
    }

    /**
     * Group 是 Tab 的业务父记录，schema 不用外键隐藏生命周期语义。
     * 这里在同一个短事务中优先 UPDATE，只在记录确实不存在时 INSERT。
     * 写事务同时串行化同 ID 的并发创建，避免两个调用都观察到“尚未创建”。
     */
    override fun saveGroup(group: BrowserTabGroupRecord) = wrapStorage {
        val values = ContentValues().apply {
            put("id", group.id)
            put("name", group.name)
            put("position", group.position)
            put("updated_at", group.updatedAtEpochMs)
        }
        val db = databaseHelper.writableDatabase
        db.beginTransaction()
        try {
            val updated = db.update("browser_tab_groups", values, "id = ?", arrayOf(group.id))
            // update() 为 0 表示新 Group；insertOrThrow 保证失败不会被伪装成保存成功。
            if (updated == 0) db.insertOrThrow("browser_tab_groups", null, values)
            db.setTransactionSuccessful()
            Unit
        } finally {
            db.endTransaction()
        }
    }

    /**
     * 保存 Tab 前在同一写事务确认 Group 存在，防止绕过上层后产生孤儿行。
     * 更新与插入分开执行，不使用隐含删除语义的 REPLACE。
     */
    override fun saveTab(tab: BrowserTabRecord) = wrapStorage {
        val values = ContentValues().apply {
            put("id", tab.id)
            put("group_id", tab.groupId)
            put("url", tab.url)
            put("title", tab.title)
            put("position", tab.position)
            put("active", if (tab.active) 1 else 0)
            put("desktop_mode", if (tab.desktopMode) 1 else 0)
            put("updated_at", tab.updatedAtEpochMs)
        }
        val db = databaseHelper.writableDatabase
        db.beginTransaction()
        try {
            val groupExists = db.rawQuery(
                "SELECT 1 FROM browser_tab_groups WHERE id = ? LIMIT 1",
                arrayOf(tab.groupId),
            ).use { cursor -> cursor.moveToFirst() }
            if (!groupExists) throw AppError.InvalidInput("TAB_GROUP_NOT_FOUND")
            val updated = db.update("browser_tabs", values, "id = ?", arrayOf(tab.id))
            if (updated == 0) db.insertOrThrow("browser_tabs", null, values)
            db.setTransactionSuccessful()
            Unit
        } finally {
            db.endTransaction()
        }
    }

    /**
     * 高频的标题/网址变化只写两列，并用 updated_at 守卫：后台队列中的旧写入不会覆盖
     * 主线程随后完成的整行保存（例如重置首页或跨组移动）。
     */
    override fun updatePageMetadata(metadata: BrowserTabPageMetadata): Boolean = wrapStorage {
        val values = ContentValues().apply {
            put("url", metadata.url)
            metadata.title?.let { put("title", it) }
            put("updated_at", metadata.updatedAtEpochMs)
        }
        databaseHelper.writableDatabase.update(
            "browser_tabs",
            values,
            "id = ? AND updated_at <= ?",
            arrayOf(metadata.tabId, metadata.updatedAtEpochMs.toString()),
        ) > 0
    }

    /**
     * 拖动重排与跨组移动使用同一事务；所有检查发生在写入和 Profile 副作用之前。
     * 完整组成员校验防止旧 UI 快照遗漏新 Tab；这里只更新已存在记录，禁止悄悄补建。
     */
    override fun applyTabOrder(tabs: List<BrowserTabRecord>) = wrapStorage {
        val db = databaseHelper.writableDatabase
        db.beginTransaction()
        try {
            // 请求中的 ID 集必须唯一且非空，更新顺序不能承担数据去重。
            val ids = tabs.mapTo(hashSetOf()) { it.id }
            require(ids.size == tabs.size && tabs.isNotEmpty()) { "INVALID_TAB_ORDER" }
            val current = listTabs()
            require(current.count { it.id in ids } == ids.size) { "TAB_ORDER_STALE" }
            // 同时覆盖原父组与目标父组，拒绝遗漏同组页面的过时 UI 请求。
            val groups = tabs.mapTo(hashSetOf()) { it.groupId }
            groups.addAll(current.filter { it.id in ids }.map { it.groupId })
            require(current.filter { it.groupId in groups }.mapTo(hashSetOf()) { it.id } == ids) { "TAB_ORDER_STALE" }
            require(listGroups().map { it.id }.containsAll(groups)) { "TAB_GROUP_NOT_FOUND" }
            // 每组最终位置从零连续；组间移动不会留下源组空洞或目标重复位置。
            tabs.groupBy { it.groupId }.values.forEach { group ->
                require(group.map { it.position }.sorted() == group.indices.toList()) { "INVALID_TAB_ORDER" }
            }
            // saveTab 复用字段映射与父记录校验；嵌套事务共同服从本次外层提交结果。
            tabs.forEach(::saveTab)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun setActiveTab(tabId: String) = wrapStorage {
        val db = databaseHelper.writableDatabase
        db.beginTransaction()
        try {
            // 无效选择必须保留旧 active，不能提交一个没有当前页的会话。
            check(db.rawQuery("SELECT 1 FROM browser_tabs WHERE id = ?", arrayOf(tabId)).use { it.moveToFirst() })
            db.execSQL("UPDATE browser_tabs SET active = 0")
            val values = ContentValues().apply {
                put("active", 1)
                put("updated_at", System.currentTimeMillis())
            }
            db.update("browser_tabs", values, "id = ?", arrayOf(tabId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun closeTabRecord(tabId: String, nextActiveTabId: String?) = wrapStorage {
        val db = databaseHelper.writableDatabase
        db.beginTransaction()
        try {
            val current = listTabs()
            // 关闭未知 ID 是失效命令，不能顺带改变其他页面的 active。
            val closing = requireNotNull(current.find { it.id == tabId }) { "UNKNOWN_TAB" }
            val remaining = current.filter { it.id != tabId }
            // 有剩余页时必须指定真实后继页；只有关闭全部页才允许 null。
            require(if (remaining.isEmpty()) nextActiveTabId == null else remaining.any { it.id == nextActiveTabId })
            db.delete("browser_tabs", "id = ?", arrayOf(tabId))
            // 仅补位受影响源组，其他组的用户顺序保持原样。
            remaining.filter { it.groupId == closing.groupId }.sortedBy { it.position }.forEachIndexed { index, tab ->
                db.update("browser_tabs", ContentValues().apply { put("position", index) }, "id = ?", arrayOf(tab.id))
            }
            // 删除当前页与选择后继页属于同一次提交，冷启动不会观察到两个 active 或没有 active。
            db.execSQL("UPDATE browser_tabs SET active = 0")
            if (nextActiveTabId != null) {
                db.update("browser_tabs", ContentValues().apply { put("active", 1) }, "id = ?", arrayOf(nextActiveTabId))
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    override fun deleteTab(tabId: String) = wrapStorage {
        databaseHelper.writableDatabase.delete("browser_tabs", "id = ?", arrayOf(tabId))
        Unit
    }

    /**
     * 业务只允许销毁空 Group；是否为空必须由 SQLite 在删除语句执行时判定。
     * 如果仍有 Tab，抛错可阻断上层后续的 Profile 删除，不能静默返回成功。
     * Group 已不存在则视为幂等成功，适配重复清理和崩溃后的再次调用。
     * 条件删除与存在性复查位于同一个写事务，避免检查期间被并发写入改变。
     */
    override fun deleteGroup(groupId: String) = wrapStorage {
        val db = databaseHelper.writableDatabase
        db.beginTransaction()
        try {
            db.delete(
                "browser_tab_groups",
                "id = ? AND NOT EXISTS (SELECT 1 FROM browser_tabs WHERE group_id = ?)",
                arrayOf(groupId, groupId),
            )
            val groupStillExists = db.rawQuery(
                "SELECT 1 FROM browser_tab_groups WHERE id = ? LIMIT 1",
                arrayOf(groupId),
            ).use { cursor -> cursor.moveToFirst() }
            if (groupStillExists) throw AppError.Storage("仍包含标签页的分组不能删除")
            // 父组删除后的连续排序也必须提交在同一事务中。
            listGroups().forEachIndexed { index, group ->
                db.update("browser_tab_groups", ContentValues().apply { put("position", index) }, "id = ?", arrayOf(group.id))
            }
            db.setTransactionSuccessful()
            Unit
        } finally {
            db.endTransaction()
        }
    }

    private inline fun <T> wrapStorage(block: () -> T): T = try {
        block()
    } catch (error: AppError) {
        throw error
    } catch (error: Exception) {
        throw AppError.Storage("Tab 数据操作失败", error)
    }

    companion object {
        private val COLUMNS = arrayOf(
            "id",
            "group_id",
            "url",
            "title",
            "position",
            "active",
            "desktop_mode",
            "updated_at",
        )
        private val GROUP_COLUMNS = arrayOf("id", "name", "position", "updated_at")
    }
}
