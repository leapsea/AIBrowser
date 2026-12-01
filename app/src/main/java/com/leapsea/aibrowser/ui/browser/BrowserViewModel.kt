package com.leapsea.aibrowser.ui.browser

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import com.leapsea.aibrowser.domain.navigation.ActivityResultRequestGate

/**
 * 浏览器 Chrome 的可恢复投影，不持有 WebView 或 Activity。
 * URL 输入框的用户草稿仍由视图层保管，避免页面进度更新覆盖正在编辑的内容。
 */
data class BrowserChromeState(
    val activeTabId: String? = null,
    val currentUrl: String = "",
    val pageTitle: String = "",
    val progress: Int = 0,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
)

class BrowserViewModel : ViewModel() {
    // 只跨配置变化保存系统回调归属，网页请求对象不会迁移到新 Activity。
    // 进程死亡后丢弃槽位和许可，不通过 SavedState 恢复任何待执行网页动作。
    val mediaPermissionResults = ActivityResultRequestGate()
    val uploadResults = ActivityResultRequestGate()
    val uploadCameraPermissionResults = ActivityResultRequestGate()

    private val mutableChrome = MutableLiveData(BrowserChromeState())
    val chrome: LiveData<BrowserChromeState> = mutableChrome

    private val current: BrowserChromeState
        get() = mutableChrome.value ?: BrowserChromeState()

    fun selectTab(tabId: String, url: String, title: String, progress: Int) {
        publish(current.copy(tabId, url, title, progress.coerceIn(0, 100)))
    }

    fun updatePage(tabId: String, url: String, title: String) {
        if (current.activeTabId != tabId) return
        publish(current.copy(currentUrl = url, pageTitle = title))
    }

    fun updateProgress(progress: Int) {
        publish(current.copy(progress = progress.coerceIn(0, 100)))
    }

    fun updateNavigation(canGoBack: Boolean, canGoForward: Boolean) {
        publish(current.copy(canGoBack = canGoBack, canGoForward = canGoForward))
    }

    private fun publish(next: BrowserChromeState) {
        if (next != current) mutableChrome.value = next
    }
}
