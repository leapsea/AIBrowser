package com.leapsea.aibrowser.core

/**
 * 纯 Kotlin 的诊断信息脱敏：刻意移除完整的 URL 查询串与片段，而不是维护参数白名单。
 */
object DiagnosticLogSanitizer {
    private const val REDACTED = "<redacted>"
    private val urlPattern = Regex("""(?i)\b(?:https?|wss?)://[^\s"'<>]+""")
    private val cookieHeaderPattern = Regex("""(?im)\b(set-cookie|cookie)\s*[:=]\s*[^\r\n]+""")
    private val authorizationHeaderPattern =
        Regex("""(?im)\bauthorization\s*[:=]\s*[^\r\n]+""")
    private val bearerPattern = Regex("""(?i)\bbearer\s+[a-z0-9._~+/-]+=*""")
    private val sensitiveValuePattern = Regex(
        """(?i)(["']?(?:password|passcode|token|secret|session(?:id)?|api[_-]?key|authorization|cookie)["']?\s*[:=]\s*)(?:"[^"]*"|'[^']*'|[^,\s&;}\]]+)""",
    )

    fun sanitize(input: String): String = input
        .replace(urlPattern) { match -> redactUrl(match.value) }
        .replace(cookieHeaderPattern) { match -> "${match.groupValues[1]}: $REDACTED" }
        .replace(authorizationHeaderPattern) { "Authorization: $REDACTED" }
        .replace(bearerPattern, "Bearer $REDACTED")
        .replace(sensitiveValuePattern) { match -> "${match.groupValues[1]}$REDACTED" }
        .take(MAX_MESSAGE_LENGTH)

    private fun redactUrl(url: String): String {
        val trailingPunctuation = url.takeLastWhile { it in ".,;:!?" }
        val urlWithoutPunctuation = url.dropLast(trailingPunctuation.length)
        val suffixIndex = urlWithoutPunctuation.indexOfFirst { it == '?' || it == '#' }
        return if (suffixIndex < 0) {
            url
        } else {
            urlWithoutPunctuation.substring(0, suffixIndex) + REDACTED + trailingPunctuation
        }
    }

    private const val MAX_MESSAGE_LENGTH = 4_096
}
