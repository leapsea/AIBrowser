package com.leapsea.aibrowser.domain.bookmarks

import com.leapsea.aibrowser.core.AppError
import java.net.URI

sealed interface HomePageDestination {
    data object Bookmarks : HomePageDestination
    data class CustomUrl(val url: String) : HomePageDestination
}

interface HomePageSettingsRepository {
    fun load(): HomePageDestination
    fun save(destination: HomePageDestination)
}

object HomePagePolicy {
    fun customUrl(raw: String): HomePageDestination.CustomUrl {
        val trimmed = raw.trim()
        val normalized = when {
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            else -> "https://$trimmed"
        }
        val uri = runCatching { URI(normalized) }.getOrNull()
        if (uri?.scheme?.lowercase() !in setOf("http", "https") || uri?.host.isNullOrBlank()) {
            throw AppError.InvalidInput("自定义首页必须是有效的 HTTP(S) 网址")
        }
        return HomePageDestination.CustomUrl(uri.toString())
    }
}
