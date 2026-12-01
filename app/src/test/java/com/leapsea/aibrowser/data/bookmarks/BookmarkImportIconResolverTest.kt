package com.leapsea.aibrowser.data.bookmarks

import com.leapsea.aibrowser.domain.bookmarks.BookmarkDraft
import com.leapsea.aibrowser.domain.bookmarks.BookmarkFaviconClient
import com.leapsea.aibrowser.domain.bookmarks.BookmarkIconStore
import com.leapsea.aibrowser.domain.bookmarks.BookmarkTreeDraft
import com.leapsea.aibrowser.domain.bookmarks.FolderDraft
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BookmarkImportIconResolverTest {
    @Test
    fun `favicon client targets the site root and discards page query`() {
        // 只验证纯 URI 策略，不执行网络抓取或 Android 位图解码。
        // 非默认端口保留，页面查询参数必须从装饰请求中移除。
        val uri = OkHttpBookmarkFaviconClient(okhttp3.OkHttpClient())
            .faviconUri("https://example.test:8443/docs/page?a=b")

        assertEquals("https://example.test:8443/favicon.ico", uri.toString())
    }

    @Test
    fun `fetches one favicon per host and attaches paths without flattening folders`() {
        // 同源图标请求应去重，节点仍保留原父子位置，不能为缓存复用拍平目录。
        val requested = CopyOnWriteArrayList<String>()
        val executor = Executors.newFixedThreadPool(2)
        try {
            val resolver = BookmarkImportIconResolver(
                client = BookmarkFaviconClient { url -> requested += url; byteArrayOf(1, 2, 3) },
                iconStore = RecordingIconStore(),
                executor = executor,
                maxWorkers = 2,
            )
            val resolved = resolver.resolve(
                BookmarkTreeDraft(
                    listOf(
                        BookmarkDraft("https://example.test/a", "A"),
                        FolderDraft("Folder", listOf(BookmarkDraft("https://example.test/b", "B"))),
                    ),
                ),
            )

            // 同源收藏共享根 favicon，但图标路径会回填到两个原位节点。
            assertEquals(1, requested.size)
            assertEquals("icons/example.test.png", (resolved.children[0] as BookmarkDraft).iconPath)
            val folder = resolved.children[1] as FolderDraft
            assertEquals("Folder", folder.title)
            assertEquals("icons/example.test.png", (folder.children.single() as BookmarkDraft).iconPath)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `keeps bookmark importable when favicon request fails`() {
        // 图标错误属于可降级装饰失败，不能撤销已经有效的书签导入内容。
        val executor = Executors.newSingleThreadExecutor()
        try {
            val resolver = BookmarkImportIconResolver(
                client = BookmarkFaviconClient { null },
                iconStore = RecordingIconStore(),
                executor = executor,
            )
            val bookmark = resolver.resolve(
                BookmarkTreeDraft(listOf(BookmarkDraft("https://missing.test/page", "Missing"))),
            ).children.single() as BookmarkDraft

            assertNull(bookmark.iconPath)
            assertTrue(bookmark.title == "Missing")
        } finally {
            executor.shutdownNow()
        }
    }

    private class RecordingIconStore : BookmarkIconStore {
        override fun save(pageUrl: String, png: ByteArray): String =
            "icons/${java.net.URI(pageUrl).host}.png"

        override fun read(relativePath: String): ByteArray? = null
    }
}
