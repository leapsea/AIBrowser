package com.leapsea.aibrowser.data.bookmarks

import android.content.Context
import com.leapsea.aibrowser.core.AppError
import com.leapsea.aibrowser.domain.bookmarks.BookmarkIconStore
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

class LocalBookmarkIconStore(context: Context) : BookmarkIconStore {
    private val filesRoot = context.filesDir
    private val iconDirectory = File(filesRoot, DIRECTORY)

    override fun save(pageUrl: String, png: ByteArray): String {
        if (png.isEmpty() || png.size > MAX_ICON_BYTES) {
            throw AppError.InvalidInput("网站图标大小无效")
        }
        val host = runCatching { URI(pageUrl).host }
            .getOrNull()
            ?.lowercase()
            ?.takeIf { it.isNotBlank() }
            ?: throw AppError.InvalidInput("网站图标缺少有效域名")
        return try {
            if (!iconDirectory.exists() && !iconDirectory.mkdirs()) {
                throw AppError.Storage("无法创建收藏图标目录")
            }
            val fileName = "${sha256(host)}.png"
            val target = File(iconDirectory, fileName)
            val temporary = File.createTempFile("bookmark-icon-", ".tmp", iconDirectory)
            try {
                temporary.outputStream().use { it.write(png) }
                try {
                    Files.move(
                        temporary.toPath(),
                        target.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                } catch (_: Exception) {
                    Files.move(
                        temporary.toPath(),
                        target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                }
            } finally {
                if (temporary.exists()) temporary.delete()
            }
            "$DIRECTORY/$fileName"
        } catch (error: AppError) {
            throw error
        } catch (error: Exception) {
            throw AppError.Storage("收藏图标保存失败", error)
        }
    }

    override fun read(relativePath: String): ByteArray? = runCatching {
        val root = iconDirectory.canonicalFile
        val requested = File(filesRoot, relativePath).canonicalFile
        if (requested.parentFile != root || !requested.isFile || requested.length() !in 1..MAX_ICON_BYTES.toLong()) {
            return null
        }
        requested.readBytes()
    }.getOrNull()

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    companion object {
        private const val DIRECTORY = "bookmark_icons"
        private const val MAX_ICON_BYTES = 128 * 1024
    }
}
