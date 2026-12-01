package com.leapsea.aibrowser.domain.upload

import java.net.URLConnection
import java.util.Locale

/**
 * 将网页 input[type=file] 的 accept 值收敛为系统文档选择器可接受的 MIME 白名单。
 * 未识别的扩展名不会直接进入 Intent；全部无效时由调用方安全地回退到通用文件类型。
 */
object WebUploadAcceptTypePolicy {
    private const val MAX_TYPES = 16
    private val mime = Regex("^[a-z0-9][a-z0-9!#$&^_.+-]*/(?:[a-z0-9!#$&^_.+-]+|\\*)$")

    fun normalize(rawTypes: Array<String>): List<String> = rawTypes
        .asSequence()
        .flatMap { it.split(',').asSequence() }
        .map(String::trim)
        .filter(String::isNotEmpty)
        .mapNotNull(::toMimeType)
        .distinct()
        .take(MAX_TYPES)
        .toList()

    /** 只有明确限定为图片的请求才进入相册或拍照路径，混合类型保持文件选择。 */
    fun acceptsOnlyImages(types: List<String>): Boolean =
        types.isNotEmpty() && types.all { it.startsWith("image/") }

    private fun toMimeType(value: String): String? {
        val normalized = value.lowercase(Locale.ROOT)
        if (mime.matches(normalized)) return normalized
        if (!normalized.startsWith('.') || normalized.length !in 2..16) return null
        return URLConnection.guessContentTypeFromName("upload$normalized")
            ?.lowercase(Locale.ROOT)
            ?.takeIf(mime::matches)
    }
}
