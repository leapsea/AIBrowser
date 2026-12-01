package com.leapsea.aibrowser.ui.networkrequests

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.leapsea.aibrowser.domain.networkrequests.NetworkRequestDetail
import com.leapsea.aibrowser.domain.networkrequests.NetworkRequestRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 详情页状态：记录被清理（换页、关闭 Tab 或进程重建）后进入 Missing。 */
sealed interface NetworkRequestDetailState {
    data object Loading : NetworkRequestDetailState
    data object Missing : NetworkRequestDetailState
    data class Content(val detail: NetworkRequestDetail) : NetworkRequestDetailState
}

/**
 * 单条请求的详情投影。
 *
 * 网络日志只记录 URL、请求方式与请求头，详情页因此只读进程内仓库，不发起任何网络请求；
 * 协程绑定 viewModelScope，页面真正结束即取消。
 */
class NetworkRequestDetailViewModel(
    private val tabId: String,
    private val requestId: Long,
    private val repository: NetworkRequestRepository,
) : ViewModel() {
    private val mutableState = MutableLiveData<NetworkRequestDetailState>(NetworkRequestDetailState.Loading)
    val state: LiveData<NetworkRequestDetailState> = mutableState

    fun load() {
        viewModelScope.launch {
            // 仓库读取放在 IO 线程，避免与 WebView 请求线程争用同一把锁时卡住主线程。
            val detail = withContext(Dispatchers.IO) { repository.detail(tabId, requestId) }
            mutableState.value = detail?.let(NetworkRequestDetailState::Content) ?: NetworkRequestDetailState.Missing
        }
    }
}
