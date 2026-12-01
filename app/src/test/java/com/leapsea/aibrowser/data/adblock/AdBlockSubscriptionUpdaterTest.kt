package com.leapsea.aibrowser.data.adblock

import com.leapsea.aibrowser.domain.adblock.AdBlockSubscription
import com.leapsea.aibrowser.domain.adblock.AdBlockSubscriptionError
import java.nio.file.Files
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 更新器：下载上限、列表校验、成功写入元数据、失败保留旧规则。 */
class AdBlockSubscriptionUpdaterTest {
    private val root = Files.createTempDirectory("adblock-updater-test").toFile()

    @After
    fun clean() {
        // 临时目录只属于本测试。
        root.deleteRecursively()
    }

    private fun client(code: Int, body: String) = OkHttpClient.Builder()
        .addInterceptor(Interceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("x")
                .body(body.toResponseBody())
                .build()
        })
        .build()

    @Test
    fun `downloader enforces https status and size limit`() {
        assertEquals("||ads.example^", OkHttpAdBlockSubscriptionDownloader(client(200, "||ads.example^")).download("https://l.test/a.txt"))
        assertThrows(IllegalArgumentException::class.java) {
            OkHttpAdBlockSubscriptionDownloader(client(200, "x")).download("http://l.test/a.txt")
        }
        val http = assertThrows(AdBlockDownloadException::class.java) {
            OkHttpAdBlockSubscriptionDownloader(client(503, "x")).download("https://l.test/a.txt")
        }
        assertEquals(AdBlockSubscriptionError.HTTP, http.reason)
        val large = assertThrows(AdBlockDownloadException::class.java) {
            OkHttpAdBlockSubscriptionDownloader(client(200, "x".repeat(100)), maxBytes = 10).download("https://l.test/a.txt")
        }
        assertEquals(AdBlockSubscriptionError.TOO_LARGE, large.reason)
    }

    @Test
    fun `successful update stores rules counts title and expiry`() {
        val repository = FileAdBlockSubscriptionRepository(root)
        repository.add(AdBlockSubscription("list", "l.test", "https://l.test/list.txt", enabled = true))
        val updater = AdBlockSubscriptionUpdater(
            repository,
            AdBlockSubscriptionDownloader { "! Title: Test List\n! Expires: 12 hours\n||ads.example^\n##.ad" },
            clock = { 99L },
        )
        val updated = updater.update("list").getOrThrow()
        assertEquals("Test List", updated.name)
        assertEquals(1, updated.networkRuleCount)
        assertEquals(1, updated.cosmeticRuleCount)
        assertEquals(12, updated.expiresHours)
        assertEquals(99L, repository.all().single().lastSuccessfulUpdateEpochMs)
        assertTrue(repository.readRules("list")!!.contains("||ads.example^"))
    }

    @Test
    fun `failures keep previous rules and record the reason`() {
        val repository = FileAdBlockSubscriptionRepository(root)
        val original = AdBlockSubscription("list", "Mine", "https://l.test/list.txt", enabled = true, lastSuccessfulUpdateEpochMs = 5L)
        repository.add(original)
        repository.storeRules(original, "||old.example^")
        val notAList = AdBlockSubscriptionUpdater(repository, AdBlockSubscriptionDownloader { "<html>error</html>" }, clock = { 9L })
        assertFalse(notAList.update("list").isSuccess)
        val stored = repository.all().single()
        assertEquals(AdBlockSubscriptionError.NOT_A_FILTER_LIST, stored.lastError)
        assertEquals(5L, stored.lastSuccessfulUpdateEpochMs)
        assertEquals("||old.example^", repository.readRules("list"))
        // 用户改过的名称不会被列表标题覆盖。
        AdBlockSubscriptionUpdater(repository, AdBlockSubscriptionDownloader { "! Title: Other\n||a.example^" }, clock = { 10L })
            .update("list")
        assertEquals("Mine", repository.all().single().name)
    }

    @Test
    fun `downloader sends its own user agent instead of okhttp default`() {
        var seen: String? = null
        val capturing = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                seen = chain.request().header("User-Agent")
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("x")
                    .body("||ads.example^".toResponseBody()).build()
            })
            .build()
        OkHttpAdBlockSubscriptionDownloader(capturing, userAgent = "AIBrowser/1 (Android; filter list updater)")
            .download("https://l.test/a.txt")
        assertEquals("AIBrowser/1 (Android; filter list updater)", seen)
    }

    @Test
    fun `adguard chinese falls back to its mirror when the primary host rejects the client`() {
        val repository = FileAdBlockSubscriptionRepository(root)
        val primary = "https://filters.adtidy.org/extension/ublock/filters/224.txt"
        repository.add(AdBlockSubscription("adguard", "AdGuard Chinese", primary, enabled = true))
        val requested = mutableListOf<String>()
        val updater = AdBlockSubscriptionUpdater(
            repository,
            AdBlockSubscriptionDownloader { url ->
                requested += url
                if (url == primary) throw AdBlockDownloadException(AdBlockSubscriptionError.HTTP)
                "! Title: AdGuard Chinese filter\n||ads.example^"
            },
            clock = { 1L },
        )
        assertTrue(updater.update("adguard").isSuccess)
        assertEquals(primary, requested.first())
        assertTrue(requested[1].startsWith("https://raw.githubusercontent.com/AdguardTeam/FiltersRegistry/"))
        assertEquals(null, repository.all().single().lastError)
    }

    @Test
    fun `custom subscriptions without mirrors keep the primary failure`() {
        val repository = FileAdBlockSubscriptionRepository(root)
        repository.add(AdBlockSubscription("list", "l.test", "https://l.test/list.txt", enabled = true))
        val updater = AdBlockSubscriptionUpdater(
            repository,
            AdBlockSubscriptionDownloader { throw AdBlockDownloadException(AdBlockSubscriptionError.HTTP) },
            clock = { 1L },
        )
        assertFalse(updater.update("list").isSuccess)
        assertEquals(AdBlockSubscriptionError.HTTP, repository.all().single().lastError)
    }
}
