package com.leapsea.aibrowser.domain.download

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.net.URI

class DownloadUrlPolicyTest {
    @Test
    fun `in app download accepts HTTPS only`() {
        assertEquals(
            "https://files.example.test/report.pdf",
            DownloadUrlPolicy.requireFor(DownloadUse.IN_APP, "https://files.example.test/report.pdf").toString(),
        )
        assertRejected {
            DownloadUrlPolicy.requireFor(DownloadUse.IN_APP, "http://files.example.test/report.pdf")
        }
    }

    @Test
    fun `external app and clipboard accept both HTTP and HTTPS`() {
        listOf(DownloadUse.EXTERNAL_APP, DownloadUse.CLIPBOARD).forEach { use ->
            assertEquals(
                "http://files.example.test/report.pdf",
                DownloadUrlPolicy.requireFor(use, "http://files.example.test/report.pdf").toString(),
            )
        }
    }

    @Test
    fun `rejects unsupported URLs credentials and missing hosts`() {
        listOf(
            "file:///tmp/report.pdf",
            "content://downloads/1",
            "https://user:secret@files.example.test/report.pdf",
            "https:/missing-host",
        ).forEach { url ->
            assertRejected { DownloadUrlPolicy.requireHttpOrHttps(url) }
        }
    }

    @Test
    fun `authenticated redirects stay on the same origin`() {
        val original = URI("https://files.example.test/start")

        assertEquals(
            "https://files.example.test:443/final",
            DownloadRedirectPolicy.resolve(
                original,
                original,
                "https://files.example.test:443/final",
                carriesWebSession = true,
            ).toString(),
        )
        assertRejected {
            DownloadRedirectPolicy.resolve(
                original,
                original,
                "https://cdn.example.test/final",
                carriesWebSession = true,
            )
        }
    }

    @Test
    fun `redirects never downgrade in app downloads to HTTP`() {
        assertRejected {
            DownloadRedirectPolicy.resolve(
                URI("https://files.example.test/start"),
                URI("https://files.example.test/start"),
                "http://files.example.test/final",
                carriesWebSession = false,
            )
        }
    }

    private fun assertRejected(action: () -> Unit) {
        try {
            action()
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // Expected policy rejection.
        }
    }
}
