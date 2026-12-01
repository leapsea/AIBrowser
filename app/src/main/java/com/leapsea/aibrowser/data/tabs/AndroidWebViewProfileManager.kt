package com.leapsea.aibrowser.data.tabs

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.webkit.ProfileStore
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.leapsea.aibrowser.core.AppLogger

/** 把用户可见的 Tab 分组映射为具名 WebView Profile，不向用户暴露 Profile 控制。 */
@SuppressLint("ApplySharedPref", "UseKtx") // Tombstones and warning state must be durable now.
class AndroidWebViewProfileManager(context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    val isSupported: Boolean
        get() = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

    /** 必须是新建 WebView 上执行的第一个操作。 */
    fun bind(webView: WebView, groupId: String) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return
        WebViewCompat.setProfile(webView, profileName(groupId))
    }

    fun cookieManager(webView: WebView): CookieManager = if (
        WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
    ) {
        WebViewCompat.getProfile(webView).cookieManager
    } else {
        CookieManager.getInstance()
    }

    fun webStorage(webView: WebView): WebStorage = if (
        WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
    ) {
        WebViewCompat.getProfile(webView).webStorage
    } else {
        WebStorage.getInstance()
    }

    /** 在最后一个 WebView 仍可访问其 Profile 时清除凭据与站点状态。 */
    fun clearBrowsingData(webView: WebView) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return
        val profile = WebViewCompat.getProfile(webView)
        profile.cookieManager.removeAllCookies { profile.cookieManager.flush() }
        profile.geolocationPermissions.clearAll()
        webView.clearCache(true)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
            WebStorageCompat.deleteBrowsingData(profile.webStorage) { /* Completion is asynchronous. */ }
        } else {
            profile.webStorage.deleteAllData()
        }
    }

    /**
     * 具名 Profile 的删除可能异步完成；失败的请求会被记为墓碑，并在下一个浏览器进程创建任何 WebView 之前重试。
     */
    fun delete(groupId: String) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return
        val name = profileName(groupId)
        addPending(name)
        // 即使最后一个 WebView 已销毁，Chromium 也会拒绝删除当前进程已加载的 Profile；墓碑会在下次运行创建 WebView 之前被消费。
    }

    fun reconcileProfiles(activeGroupIds: Collection<String>) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return
        val activeNames = activeGroupIds.mapTo(hashSetOf(), ::profileName)
        pendingNames().filter { it in activeNames }.forEach(::removePending)
        val orphanedNames = ProfileStore.getInstance().allProfileNames
            .filter { it.startsWith(PROFILE_PREFIX) && it !in activeNames }
        (pendingNames() + orphanedNames).forEach { name ->
            runCatching { ProfileStore.getInstance().deleteProfile(name) }
                .onSuccess { removePending(name) }
                .onFailure { error -> AppLogger.error("Unable to retry WebView profile deletion $name", error) }
        }
    }

    private fun pendingNames(): Set<String> =
        preferences.getStringSet(KEY_PENDING_DELETIONS, emptySet()).orEmpty().toSet()

    private fun addPending(name: String) {
        val updated = pendingNames() + name
        preferences.edit().putStringSet(KEY_PENDING_DELETIONS, updated).commit()
    }

    private fun removePending(name: String) {
        val updated = pendingNames() - name
        preferences.edit().putStringSet(KEY_PENDING_DELETIONS, updated).commit()
    }

    companion object {
        const val PREFERENCES_NAME = "webview_profile_cleanup"
        const val KEY_PENDING_DELETIONS = "pending_profile_names"
        private const val PROFILE_PREFIX = "group_"

        fun profileName(groupId: String): String = "$PROFILE_PREFIX${groupId.replace('-', '_')}"
    }
}
