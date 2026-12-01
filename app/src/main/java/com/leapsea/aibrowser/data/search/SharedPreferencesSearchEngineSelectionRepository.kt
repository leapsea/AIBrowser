package com.leapsea.aibrowser.data.search

import android.content.Context
import com.leapsea.aibrowser.domain.search.SearchEngineSelectionRepository

/** 跨 Tab group/Profile 共享默认引擎，避免将 UI 偏好耦合到 WebView profile 或内部首页脚本。 */
class SharedPreferencesSearchEngineSelectionRepository(context: Context) : SearchEngineSelectionRepository {
    // MODE_PRIVATE 让默认值属于应用而非某个 WebView profile。
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    // 缺失值由选择策略映射到稳定内置 ID，仓储本身不假设列表顺序。
    override fun loadSelectedId(): String? = preferences.getString(KEY_SELECTED_ID, null)

    override fun saveSelectedId(id: String) {
        // 同步失败必须暴露给调用方；调用方再决定是否继续本次导航。
        check(preferences.edit().putString(KEY_SELECTED_ID, id).commit()) {
            "无法保存默认搜索引擎"
        }
    }

    override fun clearSelectedId() {
        // 清空是删除最后一个默认项的唯一合法表示，不能用空字符串伪造一个 ID。
        check(preferences.edit().remove(KEY_SELECTED_ID).commit()) {
            "无法清空默认搜索引擎"
        }
    }

    private companion object {
        // 与搜索引擎 SQLite 数据分离，避免为单一偏好引入 schema 生命周期。
        const val PREFERENCES_NAME = "search_engine_selection"
        const val KEY_SELECTED_ID = "selected_id"
    }
}
