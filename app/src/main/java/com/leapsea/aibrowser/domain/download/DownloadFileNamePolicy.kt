package com.leapsea.aibrowser.domain.download

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/** 纯文件名策略：服务端元数据只是建议，永远不具有本地路径语义。 */
object DownloadFileNamePolicy {
    private const val DEFAULT_NAME = "download"
    private const val MAX_FILE_NAME_LENGTH = 120
    private const val MAX_CONTENT_DISPOSITION_LENGTH = 4_096
    private val controlChars = Regex("[\\u0000-\\u001F\\u007F]")
    private val unsafePathChars = Regex("[\\\\/:*?\"<>|]")
    private val filenameStar = Regex("(?:^|;)\\s*filename\\*\\s*=\\s*(?:\\\"([^\\\"]*)\\\"|([^;]*))", RegexOption.IGNORE_CASE)
    private val filename = Regex("(?:^|;)\\s*filename\\s*=\\s*(?:\\\"([^\\\"]*)\\\"|([^;]*))", RegexOption.IGNORE_CASE)

    fun suggest(contentDisposition: String?, url: URI, mimeType: String?): String {
        val fromHeader = contentDisposition
            ?.take(MAX_CONTENT_DISPOSITION_LENGTH)
            ?.let(::filenameFromContentDisposition)
        val fromResponseQuery = responseContentDispositionFromQuery(url)
            ?.let(::filenameFromContentDisposition)
        val fromUrl = url.rawPath
            ?.substringAfterLast('/')
            ?.takeIf(String::isNotBlank)
            ?.let(::decodePercentEncoded)
        val safe = sanitize(fromHeader ?: fromResponseQuery ?: fromUrl ?: DEFAULT_NAME)
        return addSafeExtension(safe, mimeType)
    }

    /**
     * 用户在新建任务中输入的名称与服务端建议共用同一文件名边界。
     * 这里只处理展示名，不把任何路径片段解释为本地目录。
     */
    fun normalizeUserProvided(value: String): String = sanitize(value)

    private fun filenameFromContentDisposition(value: String): String? {
        val encoded = filenameStar.find(value)?.groups?.let { it[1]?.value ?: it[2]?.value }?.trim()
        if (!encoded.isNullOrEmpty()) {
            // RFC 5987 只接受 UTF-8 百分号编码，未知字符集不作文件名解析。
            val parts = encoded.split("'", limit = 3)
            if (parts.size == 3 && parts[0].equals("UTF-8", ignoreCase = true)) {
                return decodePercentEncoded(parts[2])
            }
        }
        return filename.find(value)?.groups?.let { it[1]?.value ?: it[2]?.value }?.trim()
    }

    /**
     * CDN 签名链接常在查询参数中携带最终响应的 Content-Disposition。
     * 只读取两个公开标准形式，其他查询参数不参与文件名推导。
     */
    private fun responseContentDispositionFromQuery(url: URI): String? {
        val values = url.rawQuery.orEmpty().split('&').mapNotNull { parameter ->
            val separator = parameter.indexOf('=')
            if (separator <= 0) return@mapNotNull null
            val key = decodeQueryComponent(parameter.substring(0, separator))
            val value = parameter.substring(separator + 1)
            key.lowercase(Locale.ROOT) to value
        }.toMap()
        val encoded = values["response-content-disposition"] ?: values["rscd"] ?: return null
        return decodeQueryComponent(encoded).take(MAX_CONTENT_DISPOSITION_LENGTH)
    }

    private fun decodePercentEncoded(value: String): String = runCatching {
        // URLDecoder 会把加号当作空格，路径与 RFC 5987 需要先保护字面加号。
        URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8.name())
    }.getOrDefault(value)

    /** URL 查询参数遵循表单编码，其中加号表示空格。 */
    private fun decodeQueryComponent(value: String): String = runCatching {
        URLDecoder.decode(value, StandardCharsets.UTF_8.name())
    }.getOrDefault(value)

    private fun sanitize(value: String): String {
        val sanitized = value
            .replace(controlChars, "")
            .replace(unsafePathChars, "_")
            .trim()
            .trim('.')
            .take(MAX_FILE_NAME_LENGTH)
        return sanitized.takeIf(String::isNotBlank) ?: DEFAULT_NAME
    }

    private fun addSafeExtension(fileName: String, mimeType: String?): String {
        if (fileName.substringAfterLast('.', "").isNotBlank()) return fileName
        val extension = when (mimeType?.substringBefore(';')?.trim()?.lowercase()) {
            "application/pdf" -> "pdf"
            "application/zip" -> "zip"
            "application/json" -> "json"
            "text/plain" -> "txt"
            "text/csv" -> "csv"
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            "audio/mpeg" -> "mp3"
            "video/mp4" -> "mp4"
            else -> null
        } ?: return fileName
        return "${fileName.take(MAX_FILE_NAME_LENGTH - extension.length - 1)}.$extension"
    }
}
