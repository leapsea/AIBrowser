package com.leapsea.aibrowser.ui.resourcesniff

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import com.leapsea.aibrowser.domain.resourcesniff.ResourceSniffFilter
import com.leapsea.aibrowser.domain.resourcesniff.ResourceSniffFilterRepository
import com.leapsea.aibrowser.domain.resourcesniff.ResourceSniffRepository
import com.leapsea.aibrowser.domain.resourcesniff.SniffFormatCategory
import com.leapsea.aibrowser.domain.resourcesniff.SniffedResource

/** 嗅探页的不可变快照：开关、格式筛选与按最新优先排列的资源。 */
data class ResourceSniffUiState(
    val enabled: Boolean = false,
    val filter: ResourceSniffFilter = ResourceSniffFilter(),
    val allResources: List<SniffedResource> = emptyList(),
    val visibleResources: List<SniffedResource> = emptyList(),
)

/**
 * 页面只绑定进入时的 Tab：开关写入仓库后即对该 Tab 的后续请求生效，不影响其他 Tab。
 * 格式筛选是全局偏好，写入后所有 Tab 的嗅探页都按同一条件展示。
 */
class ResourceSniffViewModel(
    private val tabId: String,
    private val repository: ResourceSniffRepository,
    private val filterRepository: ResourceSniffFilterRepository,
) : ViewModel() {
    private val mutableState = MutableLiveData(ResourceSniffUiState(filter = filterRepository.load()))
    val state: LiveData<ResourceSniffUiState> = mutableState

    /** 轮询入口：资源由 WebView 网络线程持续追加，这里只重新投影内存快照。 */
    fun refresh() {
        val current = mutableState.value ?: ResourceSniffUiState()
        val all = newestFirst(repository.list(tabId))
        mutableState.value = current.copy(
            enabled = repository.isEnabled(tabId),
            allResources = all,
            visibleResources = all.filter(current.filter::matches),
        )
    }

    fun setEnabled(enabled: Boolean) {
        repository.setEnabled(tabId, enabled)
        refresh()
    }

    /** 切换单个格式；允许全部取消，此时列表为空并提示用户选择格式。 */
    fun toggleCategory(category: SniffFormatCategory) {
        val current = mutableState.value ?: ResourceSniffUiState()
        val categories = current.filter.categories.toMutableSet().apply {
            if (!add(category)) remove(category)
        }
        val filter = ResourceSniffFilter(categories)
        filterRepository.save(filter)
        mutableState.value = current.copy(
            filter = filter,
            visibleResources = current.allResources.filter(filter::matches),
        )
    }

    fun clear() {
        repository.clear(tabId)
        refresh()
    }

    /** 同一毫秒内发现的资源用自增 ID 兜底排序，轮询刷新时顺序不会抖动。 */
    private fun newestFirst(resources: List<SniffedResource>): List<SniffedResource> = resources.sortedWith(
        compareByDescending<SniffedResource>(SniffedResource::capturedAtEpochMs).thenByDescending(SniffedResource::id),
    )
}
