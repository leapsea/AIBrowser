package com.leapsea.aibrowser.domain.resourcesniff

import com.leapsea.aibrowser.domain.networkrequests.NetworkResourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 锁定内置格式的识别边界：扩展名优先、音视频类型兜底、HLS 与非下载请求排除。 */
class ResourceSniffClassifierTest {
    @Test
    fun `classifies built in formats by path extension`() {
        // 扩展名大小写不敏感，query 与 fragment 不影响 path 判断。
        assertEquals(SniffFormatCategory.AUDIO, classify("https://cdn.test/a/song.MP3?token=1"))
        assertEquals(SniffFormatCategory.VIDEO, classify("https://cdn.test/movie.mp4"))
        assertEquals(SniffFormatCategory.DOCUMENT, classify("https://cdn.test/report.docx"))
        assertEquals(SniffFormatCategory.PDF, classify("https://cdn.test/manual.pdf#page=2"))
    }

    @Test
    fun `query parameters do not decide the format`() {
        // 跳转参数里的扩展名不代表本次响应的类型。
        assertNull(classify("https://cdn.test/redirect?to=movie.mp4"))
    }

    @Test
    fun `media destination covers extensionless streams`() {
        // 无扩展名时只信任 Sec-Fetch-Dest 推出的音视频类型，接口请求不进入嗅探。
        assertEquals(SniffFormatCategory.VIDEO, classify("https://cdn.test/stream?id=1", NetworkResourceType.VIDEO))
        assertEquals(SniffFormatCategory.AUDIO, classify("https://cdn.test/play", NetworkResourceType.AUDIO))
        assertNull(classify("https://cdn.test/api", NetworkResourceType.XHR))
    }

    @Test
    fun `hls playlists and segments are excluded`() {
        // 即使网络分类给出 VIDEO，ts 分片单独下载也不是完整文件。
        assertNull(classify("https://cdn.test/live/index.m3u8", NetworkResourceType.PLAYLIST))
        assertNull(classify("https://cdn.test/live/seg-001.ts", NetworkResourceType.VIDEO))
    }

    @Test
    fun `blocked and non get requests are excluded`() {
        // 被拦截的资源不能借嗅探绕过拦截；非 GET 请求无法由下载器重放。
        assertNull(ResourceSniffClassifier.classify("https://cdn.test/a.mp3", "GET", blocked = true, resourceType = null))
        assertNull(ResourceSniffClassifier.classify("https://cdn.test/a.mp3", "POST", blocked = false, resourceType = null))
    }

    @Test
    fun `default filter includes every category and empty filter matches nothing`() {
        val resource = SniffedResource(1, "https://cdn.test/a.pdf", SniffFormatCategory.PDF, "pdf", 0)
        assertTrue(ResourceSniffFilter().matches(resource))
        assertFalse(ResourceSniffFilter(emptySet()).matches(resource))
    }

    // 默认按未拦截的 GET 请求分类，只有类型提示随用例变化。
    private fun classify(url: String, type: NetworkResourceType? = null): SniffFormatCategory? =
        ResourceSniffClassifier.classify(url, method = "GET", blocked = false, resourceType = type)
}
