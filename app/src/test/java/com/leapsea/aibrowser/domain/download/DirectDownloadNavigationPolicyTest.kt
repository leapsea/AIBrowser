package com.leapsea.aibrowser.domain.download

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 前置拦截只覆盖可验证的下载导航。
 * 媒体站页面与子资源必须正常加载。
 */
class DirectDownloadNavigationPolicyTest {
    @Test
    fun `routes a user clicked GitHub APK before redirect`() {
        assertTrue(
            DirectDownloadNavigationPolicy.shouldRouteToDownloader(
                url = "https://github.com/MetaCubeX/ClashMetaForAndroid/releases/download/v2.11.33/cmfa-2.11.33-meta-arm64-v8a-release.apk",
                isMainFrame = true,
                hasUserGesture = true,
            )
        )
    }

    @Test
    fun `does not route video pages or media resources`() {
        // 即使媒体 URL 是用户直接点击，也不得改变为下载页导航。
        val mediaUrls = listOf(
            "https://video.example/watch/12345",
            "https://cdn.example/movie.mp4",
            "https://cdn.example/live/master.m3u8",
            "https://cdn.example/audio.mp3",
            "https://cdn.example/poster.webp",
        )
        mediaUrls.forEach { url ->
            assertFalse(
                DirectDownloadNavigationPolicy.shouldRouteToDownloader(
                    url = url,
                    isMainFrame = true,
                    hasUserGesture = true,
                )
            )
        }
    }

    @Test
    fun `does not route subresources or redirects without a user gesture`() {
        // 扩展名命中仍需同时满足主框架与用户手势两个边界。
        val archive = "https://files.example/releases/package.zip"
        assertFalse(DirectDownloadNavigationPolicy.shouldRouteToDownloader(archive, false, true))
        assertFalse(DirectDownloadNavigationPolicy.shouldRouteToDownloader(archive, true, false))
    }
}
