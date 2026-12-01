package com.leapsea.aibrowser.ui.browser

import android.content.Intent
import android.net.Uri
import java.util.Locale

/**
 * 把不可信的 WebView 外跳 URL 转换为刻意收窄的隐式 Intent；解析出的 extras、包名、组件与 flags 一律不传递。
 */
object ExternalNavigationIntentPolicy {
    data class SafeExternalNavigation(
        val intent: Intent,
        val scheme: String,
        val destination: String,
    )

    fun parse(rawUrl: String): SafeExternalNavigation? {
        if (rawUrl.isBlank() || rawUrl.length > MAX_URL_LENGTH || rawUrl.any(Char::isISOControl)) return null
        val uri = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != INTENT_SCHEME && !isAllowedExternalUri(uri)) return null

        val safeUri: Uri = if (scheme == INTENT_SCHEME) {
            parseIntentUri(rawUrl) ?: return null
        } else {
            uri
        }
        val safeScheme = safeUri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (!isAllowedExternalUri(safeUri) || safeScheme == INTENT_SCHEME) return null

        return SafeExternalNavigation(
            intent = newImplicitIntent(safeUri, safeScheme),
            scheme = safeScheme,
            destination = safeDisplay(safeUri.toString()),
        )
    }

    private fun parseIntentUri(rawUrl: String): Uri? {
        val parsed = runCatching { Intent.parseUri(rawUrl, Intent.URI_INTENT_SCHEME) }.getOrNull()
            ?: return null
        // 不重新解释网页提供的 fallback URL，也不接受页面注入的 component/selector。
        if (parsed.component != null || parsed.selector != null || parsed.hasExtra(BROWSER_FALLBACK_URL)) {
            return null
        }
        return parsed.data
    }

    private fun newImplicitIntent(uri: Uri, scheme: String): Intent = when (scheme) {
        "tel" -> Intent(Intent.ACTION_DIAL, uri)
        "mailto", "sms", "smsto" -> Intent(Intent.ACTION_SENDTO, uri)
        else -> Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
    }

    private fun isAllowedExternalUri(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        return scheme.matches(SCHEME_PATTERN) &&
            scheme !in DISALLOWED_SCHEMES &&
            uri.userInfo == null
    }

    private fun safeDisplay(value: String): String = value
        .replace(Regex("[\\r\\n\\t]"), " ")
        .take(MAX_DESTINATION_LENGTH)

    private const val INTENT_SCHEME = "intent"
    private const val BROWSER_FALLBACK_URL = "browser_fallback_url"
    private const val MAX_URL_LENGTH = 8 * 1024
    private const val MAX_DESTINATION_LENGTH = 512

    private val SCHEME_PATTERN = Regex("[a-z][a-z0-9+.-]*")
    private val DISALLOWED_SCHEMES = setOf(
        "http", "https", "file", "content", "android.resource", "data", "javascript", "about", "blob", "aibrowser",
    )
}
