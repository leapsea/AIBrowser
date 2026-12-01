package com.leapsea.aibrowser.domain.networkrequests

import org.junit.Assert.assertEquals
import org.junit.Test

class NetworkResourceTypeClassifierTest {
    @Test
    fun `classifies media using case insensitive URL path extension`() {
        assertEquals(NetworkResourceType.IMAGE, NetworkResourceTypeClassifier.classify("https://cdn.test/a/PHOTO.JPEG?x=1"))
        assertEquals(NetworkResourceType.AUDIO, NetworkResourceTypeClassifier.classify("https://cdn.test/a/song.opus#part"))
        assertEquals(NetworkResourceType.VIDEO, NetworkResourceTypeClassifier.classify("https://cdn.test/live/stream.m3u8?token=hidden"))
    }

    @Test
    fun `does not infer type from query text`() {
        assertEquals(NetworkResourceType.OTHER, NetworkResourceTypeClassifier.classify("https://cdn.test/resource?name=photo.png"))
    }

    @Test
    fun `uses a non persisted media hint for extensionless resources`() {
        assertEquals(
            NetworkResourceType.IMAGE,
            NetworkResourceTypeClassifier.classify("https://cdn.test/resource", "image/avif,image/webp,*/*"),
        )
    }
}
