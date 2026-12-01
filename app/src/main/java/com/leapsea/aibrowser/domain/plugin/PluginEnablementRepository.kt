package com.leapsea.aibrowser.domain.plugin

interface PluginEnablementRepository {
    fun enabledPluginIds(): Set<String>
    fun setEnabled(pluginId: String, enabled: Boolean)
    /** 导入时以一次提交替换集合，避免多次 apply 留下部分状态。 */
    fun replaceEnabledPluginIds(pluginIds: Set<String>)
}
