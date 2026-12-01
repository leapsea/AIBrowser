package com.leapsea.aibrowser.data.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadParallelTransferPolicyTest {
    @Test
    fun `connection count is capped conservatively`() {
        assertEquals(1, DownloadParallelTransferPolicy.connections(-7))
        assertEquals(2, DownloadParallelTransferPolicy.connections(2))
        assertEquals(4, DownloadParallelTransferPolicy.connections(99))
    }

    @Test
    fun `split creates contiguous exact byte ranges`() {
        assertEquals(
            listOf(ByteRange(0, 3), ByteRange(4, 7), ByteRange(8, 9)),
            DownloadParallelTransferPolicy.split(10, 3),
        )
        assertEquals(listOf(ByteRange(0, 0), ByteRange(1, 1)), DownloadParallelTransferPolicy.split(2, 4))
    }

    @Test
    fun `content range must exactly bind the segment and total length`() {
        val expected = ByteRange(10, 19)
        assertTrue(DownloadParallelTransferPolicy.matchesContentRange("bytes 10-19/100", expected, 100))
        assertFalse(DownloadParallelTransferPolicy.matchesContentRange("bytes 10-20/100", expected, 100))
        assertFalse(DownloadParallelTransferPolicy.matchesContentRange("bytes 10-19/101", expected, 100))
        assertFalse(DownloadParallelTransferPolicy.matchesContentRange(null, expected, 100))
    }

    @Test
    fun `only identity encoding is safe for byte offsets`() {
        assertTrue(DownloadParallelTransferPolicy.isIdentityEncoding(null))
        assertTrue(DownloadParallelTransferPolicy.isIdentityEncoding("identity"))
        assertFalse(DownloadParallelTransferPolicy.isIdentityEncoding("gzip"))
    }

    @Test
    fun `known range length cannot exceed the in app size limit`() {
        assertTrue(DownloadParallelTransferPolicy.isSafeKnownLength(1L))
        assertTrue(DownloadParallelTransferPolicy.isSafeKnownLength(512L * 1024L * 1024L))
        assertFalse(DownloadParallelTransferPolicy.isSafeKnownLength(512L * 1024L * 1024L + 1L))
        assertFalse(DownloadParallelTransferPolicy.isSafeKnownLength(-1L))
    }

    @Test
    fun `only normalized strong etags may bind byte ranges`() {
        assertEquals("\"version-1\"", DownloadParallelTransferPolicy.canonicalStrongEtag("  \"version-1\"\t"))
        assertEquals("\"\"", DownloadParallelTransferPolicy.canonicalStrongEtag("\"\""))
        assertEquals(null, DownloadParallelTransferPolicy.canonicalStrongEtag(null))
        assertEquals(null, DownloadParallelTransferPolicy.canonicalStrongEtag(" W/\"version-1\""))
        assertEquals(null, DownloadParallelTransferPolicy.canonicalStrongEtag(" w/\"version-1\""))
        assertEquals(null, DownloadParallelTransferPolicy.canonicalStrongEtag("version-1"))
        assertEquals(null, DownloadParallelTransferPolicy.canonicalStrongEtag("\n\"version-1\""))
        assertEquals(null, DownloadParallelTransferPolicy.canonicalStrongEtag("\"version\n1\""))
    }
}
