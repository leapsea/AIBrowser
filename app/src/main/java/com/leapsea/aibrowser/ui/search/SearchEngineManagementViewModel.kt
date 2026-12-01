package com.leapsea.aibrowser.ui.search

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import com.leapsea.aibrowser.domain.search.SearchEngine
import com.leapsea.aibrowser.domain.search.SearchEngineRepository
import com.leapsea.aibrowser.domain.search.SearchEngineSelectionPolicy
import com.leapsea.aibrowser.domain.search.SearchEngineSelectionRepository

data class SearchEngineManagementState(
    val engines: List<SearchEngine> = emptyList(),
    val selectedId: String? = null,
    val loadFailed: Boolean = false,
)

/** 搜索引擎数据与默认选择的事务边界，View 不直接访问两个 Repository。 */
class SearchEngineManagementViewModel(
    private val repository: SearchEngineRepository,
    private val selectionRepository: SearchEngineSelectionRepository,
) : ViewModel() {
    private val mutableState = MutableLiveData(SearchEngineManagementState())
    val state: LiveData<SearchEngineManagementState> = mutableState

    fun load() {
        // 列表和选中 ID 在同一次投影中发布，避免 Activity 观察到半更新状态。
        mutableState.value = runCatching {
            val engines = repository.list()
            var selectedId = selectionRepository.loadSelectedId()
            if (selectedId == null) {
                SearchEngineSelectionPolicy.initialSelectionId(engines, null)?.let { initialId ->
                    selectionRepository.saveSelectedId(initialId)
                    selectedId = initialId
                }
            }
            SearchEngineManagementState(engines, selectedId)
        }.getOrElse { SearchEngineManagementState(loadFailed = true) }
    }

    fun reorder(ids: List<String>): Boolean = runCatching {
        // 仓储成功后才调整内存顺序；失败则重读事实源。
        repository.reorder(ids)
        val current = mutableState.value ?: SearchEngineManagementState()
        mutableState.value = current.copy(
            engines = ids.mapNotNull { id -> current.engines.firstOrNull { it.id == id } },
        )
    }.onFailure { load() }.isSuccess

    fun selectDefault(id: String): Boolean = runCatching {
        // 默认项使用稳定 ID，不与当前显示位置绑定。
        selectionRepository.saveSelectedId(id)
        mutableState.value = (mutableState.value ?: SearchEngineManagementState()).copy(selectedId = id)
    }.isSuccess

    fun save(existing: SearchEngine?, name: String, template: String): Boolean = runCatching {
        // 新建和编辑共用一个重读边界，不在 UI 中乐观合成引擎。
        if (existing == null) repository.add(name, template)
        else repository.update(existing.id, name, template)
    }.onSuccess { load() }.isSuccess

    fun delete(engine: SearchEngine): Boolean {
        val current = mutableState.value ?: return false
        val resolvedDefaultId = SearchEngineSelectionPolicy.selected(current.engines, current.selectedId)?.id
        val replacementId = if (engine.id == resolvedDefaultId) {
            SearchEngineSelectionPolicy.replacementAfterDelete(current.engines, engine.id)
        } else {
            null
        }
        return runCatching {
            // 删除默认项前先落盘替代项，保证不会留下悬空选择。
            if (engine.id == resolvedDefaultId) saveSelection(replacementId)
            repository.delete(engine.id)
        }.onSuccess {
            load()
        }.onFailure {
            // 删除失败时尽力恢复原默认项，随后重读真实数据。
            if (engine.id == resolvedDefaultId) runCatching { saveSelection(current.selectedId) }
            load()
        }.isSuccess
    }

    private fun saveSelection(id: String?) {
        // null 是显式清除语义，不会被编码成空字符串。
        if (id == null) selectionRepository.clearSelectedId() else selectionRepository.saveSelectedId(id)
    }
}
