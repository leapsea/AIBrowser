package com.leapsea.aibrowser.domain.navigation

import java.net.URI
import java.util.Locale

/** 校验 Android 导出浏览器入口传入的不可信 URL。 */
object BrowserViewIntentPolicy {
    const val ACTION_VIEW = "android.intent.action.VIEW"

    fun resolve(action: String?, dataUrl: String?, launchedFromHistory: Boolean): String? {
        if (action != ACTION_VIEW || launchedFromHistory || dataUrl.isNullOrBlank()) return null
        val uri = runCatching { URI(dataUrl.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme !in setOf("http", "https") || uri.host.isNullOrBlank() || uri.rawUserInfo != null) {
            return null
        }
        return uri.toString()
    }
}
