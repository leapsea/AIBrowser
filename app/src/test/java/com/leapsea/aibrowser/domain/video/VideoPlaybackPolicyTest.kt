package com.leapsea.aibrowser.domain.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoPlaybackPolicyTest {
    @Test
    fun `background playback and native player are opt in`() {
        val defaults = VideoPlaybackSettings()
        assertFalse(defaults.backgroundPlayback)
        assertFalse(defaults.builtInPlayerEnabled)
        assertTrue(defaults.speedControlEnabled)
        assertTrue(defaults.autoPictureInPicture)
    }

    @Test
    fun `speed options go beyond two times and labels drop trailing zeros`() {
        assertTrue(VideoSpeedPolicy.SPEEDS.contains(VideoSpeedPolicy.NORMAL))
        assertTrue(VideoSpeedPolicy.SPEEDS.max() > 2f)
        assertEquals("1x", VideoSpeedPolicy.label(1f))
        assertEquals("1.25x", VideoSpeedPolicy.label(1.25f))
        assertEquals("2.5x", VideoSpeedPolicy.label(2.5f))
        assertEquals(1.25f, VideoSpeedPolicy.nearest(1.3f))
        assertEquals(4f, VideoSpeedPolicy.nearest(16f))
    }

    @Test
    fun `only http sources can leave the web page`() {
        assertTrue(NativePlayableSourcePolicy.isPlayable("https://cdn.example.com/a.mp4"))
        assertTrue(NativePlayableSourcePolicy.isPlayable("http://example.com/live.m3u8"))
        assertFalse(NativePlayableSourcePolicy.isPlayable("blob:https://example.com/1234"))
        assertFalse(NativePlayableSourcePolicy.isPlayable("data:video/mp4;base64,AAAA"))
        assertFalse(NativePlayableSourcePolicy.isPlayable(""))
        assertFalse(NativePlayableSourcePolicy.isPlayable(null))
    }

    @Test
    fun `referer follows strict origin when cross origin`() {
        val page = "https://video.example.com/watch?v=1#t=30"
        assertEquals(
            "https://video.example.com/watch?v=1",
            MediaRefererPolicy.refererFor(page, "https://video.example.com/media/1.mp4"),
        )
        assertEquals(
            "https://video.example.com/",
            MediaRefererPolicy.refererFor(page, "https://cdn.other.net/seg/1.ts"),
        )
        // HTTPS 页面不把来源泄露给明文请求。
        assertNull(MediaRefererPolicy.refererFor(page, "http://cdn.other.net/a.mp4"))
        assertNull(MediaRefererPolicy.refererFor(null, "https://cdn.other.net/a.mp4"))
        assertEquals(
            "http://local.test:8080/",
            MediaRefererPolicy.refererFor("http://local.test:8080/page", "http://cdn.test/a.mp4"),
        )
    }
}
