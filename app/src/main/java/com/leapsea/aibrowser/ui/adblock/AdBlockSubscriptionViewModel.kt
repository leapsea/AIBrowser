package com.leapsea.aibrowser.ui.adblock

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.leapsea.aibrowser.domain.adblock.AdBlockSubscription
import com.leapsea.aibrowser.domain.adblock.AdBlockSubscriptionPolicy
import com.leapsea.aibrowser.domain.adblock.AdBlockSubscriptionPreset
import com.leapsea.aibrowser.domain.adblock.AdBlockSubscriptionPresets
import com.leapsea.aibrowser.domain.adblock.AdBlockSubscriptionRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 一次性提示；Activity 展示后调用 [AdBlockSubscriptionViewModel.consumeMessage] 清除。 */
enum class AdBlockSubscriptionMessage {
    ADDED,
    ADDED_UPDATE_FAILED,
    DUPLICATE,
    INVALID_URL,
    UPDATED,
    UPDATE_FAILED,
    STORAGE_FAILED,
}

data class AdBlockSubscriptionUiState(
    val subscriptions: List<AdBlockSubscription> = emptyList(),
    val updatingIds: Set<String> = emptySet(),
    val filteringEnabled: Boolean = true,
    val message: AdBlockSubscriptionMessage? = null,
    val loaded: Boolean = false,
)

/**
 * 订阅源管理的状态与命令：添加（预设或自定义 URL）、启停、删除、单个/全部更新。
 *
 * 所有仓储与网络调用在 IO 调度器执行，结果回到主线程合并进不可变状态；
 * 正在更新的订阅 ID 进入 [AdBlockSubscriptionUiState.updatingIds]，重复点击被忽略。
 * 更新函数以 [update] 注入，便于 JVM 测试替换网络实现。
 */
class AdBlockSubscriptionViewModel(
    private val repository: AdBlockSubscriptionRepository,
    private val update: (String) -> Result<AdBlockSubscription>,
    private val filteringEnabled: () -> Boolean,
) : ViewModel() {
    private val mutableState = MutableLiveData(AdBlockSubscriptionUiState())
    val state: LiveData<AdBlockSubscriptionUiState> = mutableState
    // LiveData 初值非空，这里只为类型安全兜底。
    private val current: AdBlockSubscriptionUiState get() = mutableState.value ?: AdBlockSubscriptionUiState()

    fun load() {
        viewModelScope.launch { reload() }
    }

    /** 未添加的预设，推荐项排在前面。 */
    fun availablePresets(): List<AdBlockSubscriptionPreset> {
        // 以当前状态快照判断去重，无需再次访问仓储。
        val existing = current.subscriptions
        return AdBlockSubscriptionPresets.all
            .filterNot { preset -> AdBlockSubscriptionPolicy.isDuplicateUrl(existing, preset.url) }
            .sortedByDescending { it.recommended }
    }

    fun addPreset(preset: AdBlockSubscriptionPreset) = add(preset.url, preset.name)

    /** 自定义地址先规范化校验；添加成功后立即下载一次。 */
    fun add(rawUrl: String, requestedName: String?) {
        // 非 HTTPS 或无法解析的地址在主线程即可判定，不发起任何 I/O。
        val url = runCatching { AdBlockSubscriptionPolicy.normalizeUrl(rawUrl) }.getOrNull()
        if (url == null) {
            mutableState.value = current.copy(message = AdBlockSubscriptionMessage.INVALID_URL)
            return
        }
        val subscription = AdBlockSubscription(
            id = AdBlockSubscriptionPolicy.idFor(url),
            name = AdBlockSubscriptionPolicy.displayName(requestedName, url),
            url = url,
            enabled = true,
        )
        viewModelScope.launch {
            // 仓储写盘在 IO 线程执行；失败与重复都按 DUPLICATE 提示，不暴露异常文本。
            val added = withContext(Dispatchers.IO) { runCatching { repository.add(subscription) }.getOrDefault(false) }
            if (!added) {
                mutableState.value = current.copy(message = AdBlockSubscriptionMessage.DUPLICATE)
                return@launch
            }
            // 先刷新列表让新订阅立即可见，再开始下载。
            reload()
            val success = runUpdate(subscription.id)
            reload(if (success) AdBlockSubscriptionMessage.ADDED else AdBlockSubscriptionMessage.ADDED_UPDATE_FAILED)
        }
    }

    // 启停只改元数据；规则正文保留，再次启用无需重新下载。
    fun setEnabled(id: String, enabled: Boolean) {
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) { runCatching { repository.setEnabled(id, enabled) }.isSuccess }
            reload(if (saved) null else AdBlockSubscriptionMessage.STORAGE_FAILED)
        }
    }

    // 删除同时移除规则文件；失败时提示存储错误并保留列表。
    fun delete(id: String) {
        viewModelScope.launch {
            val deleted = withContext(Dispatchers.IO) { runCatching { repository.delete(id) }.isSuccess }
            reload(if (deleted) null else AdBlockSubscriptionMessage.STORAGE_FAILED)
        }
    }

    fun updateNow(id: String) {
        if (id in current.updatingIds) return
        viewModelScope.launch {
            val success = runUpdate(id)
            reload(if (success) AdBlockSubscriptionMessage.UPDATED else AdBlockSubscriptionMessage.UPDATE_FAILED)
        }
    }

    /** 逐个顺序更新，避免同时下载多个大型列表；任一失败时整体提示失败。 */
    fun updateAll() {
        // 已在单独更新中的订阅跳过，避免同一订阅并发下载。
        val ids = current.subscriptions.map { it.id }.filterNot { it in current.updatingIds }
        if (ids.isEmpty()) return
        viewModelScope.launch {
            var allSucceeded = true
            ids.forEach { id -> if (!runUpdate(id)) allSucceeded = false }
            reload(if (allSucceeded) AdBlockSubscriptionMessage.UPDATED else AdBlockSubscriptionMessage.UPDATE_FAILED)
        }
    }

    // Activity 展示提示后调用，确保一次性语义。
    fun consumeMessage() {
        if (current.message != null) mutableState.value = current.copy(message = null)
    }

    // 更新期间把 ID 放入 updatingIds，列表据此显示“正在更新”。
    private suspend fun runUpdate(id: String): Boolean {
        mutableState.value = current.copy(updatingIds = current.updatingIds + id)
        val success = withContext(Dispatchers.IO) { update(id).isSuccess }
        mutableState.value = current.copy(updatingIds = current.updatingIds - id)
        return success
    }

    // 读取失败时保留上一份列表，避免一次 I/O 错误把界面清空。
    private suspend fun reload(message: AdBlockSubscriptionMessage? = current.message) {
        val (subscriptions, enabled) = withContext(Dispatchers.IO) {
            runCatching { repository.all() }.getOrDefault(current.subscriptions) to filteringEnabled()
        }
        mutableState.value = current.copy(
            subscriptions = subscriptions,
            filteringEnabled = enabled,
            message = message,
            loaded = true,
        )
    }
}
