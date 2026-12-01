package com.leapsea.aibrowser.data.automation

import android.content.ContentValues
import android.database.Cursor
import com.leapsea.aibrowser.core.AppError
import com.leapsea.aibrowser.domain.automation.AutomationRepository
import com.leapsea.aibrowser.domain.automation.AutomationRule
import com.leapsea.aibrowser.domain.automation.RuleSubscription
import com.leapsea.aibrowser.domain.automation.RuleEnablementPolicy
import com.leapsea.aibrowser.domain.automation.RuleValidator
import java.net.URI

/**
 * SQLite 只保存规则和订阅；运行中的自动化会话由进程内协调器独占，不能通过此仓储恢复。
 */
class SQLiteAutomationRepository(
    private val databaseHelper: BrowserDatabaseHelper,
) : AutomationRepository {

    override fun listRules(): List<AutomationRule> = wrapStorage {
        databaseHelper.readableDatabase.query(
            "rules",
            RULE_COLUMNS,
            null,
            null,
            null,
            null,
            "name COLLATE NOCASE",
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.toRule()) } }
    }

    override fun findRule(id: String): AutomationRule? = wrapStorage {
        databaseHelper.readableDatabase.query(
            "rules",
            RULE_COLUMNS,
            "id = ?",
            arrayOf(id),
            null,
            null,
            null,
            "1",
        ).use { cursor -> if (cursor.moveToFirst()) cursor.toRule() else null }
    }

    override fun findMatchingRule(url: String, intent: String?): AutomationRule? {
        val host = RuleValidator.requireHttpUrl(url).host.lowercase()
        return listRules()
            .asSequence()
            .filter { it.enabled }
            .filter { hostMatches(host, it.hostPattern) }
            .sortedByDescending { rule -> if (rule.intent == intent) 1 else 0 }
            .firstOrNull { it.intent == null || intent == null || it.intent == intent }
    }

    override fun setRuleEnabled(id: String, enabled: Boolean) = wrapStorage {
        val values = ContentValues().apply { put("enabled", if (enabled) 1 else 0) }
        val updated = databaseHelper.writableDatabase.update("rules", values, "id = ?", arrayOf(id))
        if (updated != 1) throw AppError.InvalidInput("要修改的规则不存在")
        Unit
    }

    override fun replaceRulesFromSource(sourceUrl: String, rules: List<AutomationRule>) = wrapStorage {
        RuleValidator.validateFeed(rules)
        val db = databaseHelper.writableDatabase
        db.beginTransaction()
        try {
            val previous = listRules().filter { it.sourceUrl == sourceUrl }.associateBy { it.id }
            db.delete("rules", "source_url = ?", arrayOf(sourceUrl))
            rules.forEach { incoming ->
                val existing = previous[incoming.id]
                insertRule(db = db, rule = RuleEnablementPolicy.merge(existing, incoming))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun addSubscription(url: String, publicKeyPem: String): Long = wrapStorage {
        val uri = RuleValidator.requireHttpUrl(url)
        if (uri.scheme != "https") throw AppError.InvalidInput("规则订阅必须使用 HTTPS")
        if (publicKeyPem.isBlank()) throw AppError.InvalidInput("订阅公钥不能为空")
        val values = ContentValues().apply {
            put("url", url)
            put("public_key_pem", publicKeyPem.trim())
            put("enabled", 1)
        }
        databaseHelper.writableDatabase.insertWithOnConflict(
            "subscriptions",
            null,
            values,
            android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    override fun listSubscriptions(): List<RuleSubscription> = wrapStorage {
        databaseHelper.readableDatabase.query(
            "subscriptions",
            arrayOf("id", "url", "public_key_pem", "enabled", "last_sync"),
            null,
            null,
            null,
            null,
            "id DESC",
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        RuleSubscription(
                            id = cursor.getLong(0),
                            url = cursor.getString(1),
                            publicKeyPem = cursor.getString(2),
                            enabled = cursor.getInt(3) == 1,
                            lastSyncEpochMs = if (cursor.isNull(4)) null else cursor.getLong(4),
                        )
                    )
                }
            }
        }
    }

    override fun markSubscriptionSynced(id: Long, epochMs: Long) = wrapStorage {
        val values = ContentValues().apply { put("last_sync", epochMs) }
        databaseHelper.writableDatabase.update("subscriptions", values, "id = ?", arrayOf(id.toString()))
        Unit
    }

    private fun insertRule(db: android.database.sqlite.SQLiteDatabase, rule: AutomationRule) {
        val values = ContentValues().apply {
            put("id", rule.id)
            put("name", rule.name)
            put("version", rule.version)
            put("enabled", if (rule.enabled) 1 else 0)
            put("source_url", rule.sourceUrl)
            put("host_pattern", rule.hostPattern)
            put("intent", rule.intent)
            put("steps_json", RuleJsonCodec.encodeSteps(rule.steps))
        }
        db.insertWithOnConflict("rules", null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun Cursor.toRule() = AutomationRule(
        id = getString(0),
        name = getString(1),
        version = getInt(2),
        enabled = getInt(3) == 1,
        sourceUrl = if (isNull(4)) null else getString(4),
        hostPattern = getString(5),
        intent = if (isNull(6)) null else getString(6),
        steps = RuleJsonCodec.decodeSteps(getString(7)),
    )

    private fun hostMatches(host: String, pattern: String): Boolean {
        val normalized = pattern.lowercase()
        return when {
            normalized.startsWith("*.") -> {
                val suffix = normalized.removePrefix("*.")
                host == suffix || host.endsWith(".$suffix")
            }
            else -> host == normalized
        }
    }

    private inline fun <T> wrapStorage(block: () -> T): T = try {
        block()
    } catch (error: AppError) {
        throw error
    } catch (error: Exception) {
        throw AppError.Storage("本地数据操作失败", error)
    }

    companion object {
        private val RULE_COLUMNS = arrayOf(
            "id", "name", "version", "enabled", "source_url", "host_pattern", "intent", "steps_json"
        )
    }
}
