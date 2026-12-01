package com.leapsea.aibrowser.data.resourcesniff

import android.content.Context
import androidx.core.content.edit
import com.leapsea.aibrowser.domain.resourcesniff.ResourceSniffFilter
import com.leapsea.aibrowser.domain.resourcesniff.ResourceSniffFilterRepository
import com.leapsea.aibrowser.domain.resourcesniff.SniffFormatCategory

/**
 * 以枚举名集合保存格式筛选。从未保存过时返回默认的全部格式；
 * 旧版本中已不存在的分类名在读取时忽略，不会导致崩溃。
 */
class SharedPreferencesResourceSniffFilterRepository(context: Context) : ResourceSniffFilterRepository {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun load(): ResourceSniffFilter {
        val saved = preferences.getStringSet(KEY_CATEGORIES, null) ?: return ResourceSniffFilter()
        val categories = SniffFormatCategory.entries.filterTo(linkedSetOf()) { it.name in saved }
        return ResourceSniffFilter(categories)
    }

    override fun save(filter: ResourceSniffFilter) {
        // 筛选只是展示偏好，异步写入即可，失败时下次仍按旧值展示。
        preferences.edit { putStringSet(KEY_CATEGORIES, filter.categories.mapTo(hashSetOf()) { it.name }) }
    }

    private companion object {
        const val PREFERENCES_NAME = "resource_sniff_filter"
        const val KEY_CATEGORIES = "categories"
    }
}
