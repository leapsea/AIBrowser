package com.leapsea.aibrowser.data.adblock

import android.content.Context
import org.json.JSONArray

/**
 * 读取旧版存放在 SharedPreferences 单个 key 中的订阅（含全部规则文本），只用于一次性迁移。
 * 解码失败返回 null：不迁移也不删除，保留旧数据供后续版本排查。
 */
class LegacyAdBlockSubscriptionReader(private val context: Context) {
    fun read(): List<LegacyAdBlockSubscription>? {
        // 只读一次：调用方在迁移完成后删除整个偏好文件。
        val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
        val encoded = preferences.getString(STORAGE_KEY, null)?.takeIf(String::isNotBlank) ?: return null
        return runCatching {
            val array = JSONArray(encoded)
            (0 until array.length()).map { index ->
                val item = array.getJSONObject(index)
                val rules = item.getJSONArray("rules")
                LegacyAdBlockSubscription(
                    id = item.getString("id"),
                    name = item.getString("name"),
                    url = item.getString("url"),
                    enabled = item.getBoolean("enabled"),
                    lastSuccessfulUpdateEpochMs = if (item.isNull("lastSuccessfulUpdateEpochMs")) null
                    else item.getLong("lastSuccessfulUpdateEpochMs"),
                    rules = (0 until rules.length()).map(rules::getString),
                )
            }
        }.getOrNull()
    }

    /** 新格式落盘成功后才删除旧文件，迁移中断时下次启动仍可重试。 */
    fun delete() {
        context.deleteSharedPreferences(PREFERENCES_NAME)
    }

    private companion object {
        const val PREFERENCES_NAME = "adblock_subscriptions"
        const val STORAGE_KEY = "adblock_subscriptions"
    }
}
