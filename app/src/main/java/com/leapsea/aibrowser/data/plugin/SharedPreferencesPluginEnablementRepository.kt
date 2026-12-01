package com.leapsea.aibrowser.data.plugin

import android.annotation.SuppressLint
import android.content.Context
import com.leapsea.aibrowser.domain.plugin.PluginEnablementRepository

/**
 * 插件开关只保存内置插件的稳定 ID，不保存资源路径或加载代码。
 * 单项操作服务日常 UI，整体替换服务经全量校验的备份恢复。
 */
class SharedPreferencesPluginEnablementRepository(context: Context) : PluginEnablementRepository {
    private val preferences = context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun enabledPluginIds(): Set<String> =
        preferences.getStringSet(KEY_ENABLED_PLUGIN_IDS, emptySet()).orEmpty().toSet()

    override fun setEnabled(pluginId: String, enabled: Boolean) {
        require(pluginId.isNotBlank()) { "pluginId cannot be blank" }
        val next = enabledPluginIds().toMutableSet().apply {
            if (enabled) add(pluginId) else remove(pluginId)
        }
        preferences.edit().putStringSet(KEY_ENABLED_PLUGIN_IDS, next).apply()
    }

    @SuppressLint("UseKtx") // 必须检查同步 commit 的布尔结果，KTX edit 不暴露该结果。
    override fun replaceEnabledPluginIds(pluginIds: Set<String>) {
        // 同步提交的失败必须暴露给上层，便于导入协调器执行回滚。
        require(pluginIds.none(String::isBlank)) { "pluginId cannot be blank" }
        check(preferences.edit().putStringSet(KEY_ENABLED_PLUGIN_IDS, pluginIds.toSet()).commit()) {
            "无法恢复插件开关设置"
        }
    }

    private companion object {
        const val PREFERENCES_NAME = "plugin_enablement"
        const val KEY_ENABLED_PLUGIN_IDS = "enabled_plugin_ids"
    }
}
