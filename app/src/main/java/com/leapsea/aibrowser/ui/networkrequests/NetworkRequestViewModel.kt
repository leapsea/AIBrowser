package com.leapsea.aibrowser.ui.networkrequests

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import com.leapsea.aibrowser.domain.networkrequests.NetworkRequestRecord
import com.leapsea.aibrowser.domain.networkrequests.NetworkRequestRepository
import com.leapsea.aibrowser.domain.networkrequests.NetworkResourceType

/** 当前 Tab 的资源审计列表状态，Activity 只负责将不可变快照投影到 View。 */
data class NetworkRequestUiState(
    val allRecords: List<NetworkRequestRecord> = emptyList(),
    val visibleRecords: List<NetworkRequestRecord> = emptyList(),
    val filter: NetworkRequestFilter = NetworkRequestFilter.ALL,
    val query: String = "",
)

enum class NetworkRequestFilter(vararg val types: NetworkResourceType) {
    ALL,
    DOCUMENT(NetworkResourceType.DOCUMENT),
    SCRIPT(NetworkResourceType.SCRIPT),
    STYLE(NetworkResourceType.STYLESHEET),
    IMAGE(NetworkResourceType.IMAGE),
    XHR(NetworkResourceType.XHR),
    AUDIO(NetworkResourceType.AUDIO),
    VIDEO(NetworkResourceType.VIDEO, NetworkResourceType.PLAYLIST),
    ;

    private val acceptedTypes = types.toSet()

    fun matches(record: NetworkRequestRecord): Boolean =
        acceptedTypes.isEmpty() || record.resourceType in acceptedTypes
}

/**
 * 展示层始终将最新记录放在顶部，不改变 Repository 的追加与滚动淘汰语义。
 * 多个请求落在同一毫秒时使用自增 ID 倒序，避免轮询刷新后顺序抖动。
 */
object NetworkRequestDisplayOrder {
    fun newestFirst(records: Collection<NetworkRequestRecord>): List<NetworkRequestRecord> = records.sortedWith(
        compareByDescending<NetworkRequestRecord>(NetworkRequestRecord::capturedAtEpochMs)
            .thenByDescending(NetworkRequestRecord::id),
    )
}

/** 只匹配列表中已有的请求元数据，不读取正文、请求头或其他 Tab 的记录。 */
object NetworkRequestSearch {
    fun select(
        records: List<NetworkRequestRecord>,
        filter: NetworkRequestFilter,
        query: String,
    ): List<NetworkRequestRecord> = records.filter { filter.matches(it) && matches(it, query) }

    fun matches(record: NetworkRequestRecord, query: String): Boolean {
        val term = query.trim()
        if (term.isEmpty()) return true
        // 只在请求侧字段中检索：URL、请求方式与资源类型。
        return record.url.contains(term, ignoreCase = true) ||
            record.method.contains(term, ignoreCase = true) ||
            record.resourceType.name.contains(term, ignoreCase = true)
    }
}

/**
 * 将轮询、类型筛选、关键词搜索与清理收口到 ViewModel，避免屏幕重建后丢失当前条件。
 * Repository 始终以 tabId 为边界，不存在跨 Tab 的全局列表副本。
 */
class NetworkRequestViewModel(
    private val tabId: String,
    private val repository: NetworkRequestRepository,
) : ViewModel() {
    private val mutableState = MutableLiveData(NetworkRequestUiState())
    val state: LiveData<NetworkRequestUiState> = mutableState

    fun refresh() {
        // 列表只读取创建页面时绑定的 tabId，不跟随浏览器后续切换。
        val currentFilter = mutableState.value?.filter ?: NetworkRequestFilter.ALL
        val currentQuery = mutableState.value?.query.orEmpty()
        val allRecords = NetworkRequestDisplayOrder.newestFirst(repository.list(tabId))
        mutableState.value = NetworkRequestUiState(
            allRecords = allRecords,
            visibleRecords = NetworkRequestSearch.select(allRecords, currentFilter, currentQuery),
            filter = currentFilter,
            query = currentQuery,
        )
    }

    fun selectFilter(filter: NetworkRequestFilter) {
        // 筛选是纯内存投影，切换选项不会读取缓存正文或网络。
        if (mutableState.value?.filter == filter) return
        val allRecords = mutableState.value?.allRecords
            ?: NetworkRequestDisplayOrder.newestFirst(repository.list(tabId))
        val currentQuery = mutableState.value?.query.orEmpty()
        mutableState.value = NetworkRequestUiState(
            allRecords = allRecords,
            visibleRecords = NetworkRequestSearch.select(allRecords, filter, currentQuery),
            filter = filter,
            query = currentQuery,
        )
    }

    /** 键入时只投影已读取的快照；下次轮询会用同一关键词筛选新增记录。 */
    fun setQuery(query: String) {
        if (mutableState.value?.query == query) return
        val current = mutableState.value ?: NetworkRequestUiState()
        mutableState.value = current.copy(
            visibleRecords = NetworkRequestSearch.select(current.allRecords, current.filter, query),
            query = query,
        )
    }

    fun clear() {
        repository.clear(tabId)
        refresh()
    }

}
