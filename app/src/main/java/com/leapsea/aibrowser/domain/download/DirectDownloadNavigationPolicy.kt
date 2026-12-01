package com.leapsea.aibrowser.domain.download

import java.net.URI
import java.util.Locale

/**
 * 只将用户主动点击的高置信度下载地址交给内建下载器。
 * 媒体和网页文档不在允许列表中，视频站的页面导航不会被误判。
 */
object DirectDownloadNavigationPolicy {
    private val artifactExtensions = setOf(
        "apk", "apks", "xapk", "aab",
        "zip", "7z", "rar", "tar", "tgz", "gz", "bz2", "xz",
        "exe", "msi", "dmg", "pkg", "deb", "rpm", "iso",
    )

    fun shouldRouteToDownloader(
        url: String,
        isMainFrame: Boolean,
        hasUserGesture: Boolean,
    ): Boolean {
        if (!isMainFrame || !hasUserGesture) return false
        val uri = runCatching { DownloadUrlPolicy.requireHttpOrHttps(url) }.getOrNull() ?: return false
        return extension(uri) in artifactExtensions
    }

    private fun extension(uri: URI): String? {
        val fileName = uri.rawPath?.substringAfterLast('/').orEmpty()
        return fileName.substringAfterLast('.', "")
            .lowercase(Locale.ROOT)
            .takeIf(String::isNotBlank)
    }
}
