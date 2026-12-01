package com.leapsea.aibrowser.ui.networkrequests

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRule
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRuleRepository

data class NetworkFilterRuleUiState(
    // query 保留用户原始输入，visibleRules 才使用归一化文本派生。
    val query: String = "",
    val allRules: List<UserNetworkFilterRule> = emptyList(),
    val visibleRules: List<UserNetworkFilterRule> = emptyList(),
)

class NetworkFilterRuleManagementViewModel(
    private val repository: UserNetworkFilterRuleRepository,
) : ViewModel() {
    private val mutableState = MutableLiveData(NetworkFilterRuleUiState())
    val state: LiveData<NetworkFilterRuleUiState> = mutableState

    /** 每次刷新都从共享仓储重建不可变快照，返回页面时不会展示旧启用状态。 */
    fun refresh(query: String = mutableState.value?.query.orEmpty()) {
        val normalizedQuery = query.trim().lowercase()
        val all = repository.rules()
        mutableState.value = NetworkFilterRuleUiState(
            query = query,
            allRules = all,
            visibleRules = all.filter { normalizedQuery.isBlank() || normalizedQuery in it.value.lowercase() },
        )
    }

    fun setEnabled(rule: UserNetworkFilterRule, enabled: Boolean) {
        // 仓储负责规则归一化；UI 不直接修改 SharedPreferences 集合。
        repository.setEnabled(rule, enabled)
        refresh()
    }

    fun remove(rule: UserNetworkFilterRule) {
        // 删除后沿用当前 query，搜索结果不会突然跳回完整列表。
        repository.remove(rule)
        refresh()
    }
}
