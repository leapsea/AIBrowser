package com.leapsea.aibrowser.domain.download.tasks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 公共创建接口把 Cookie 单独编码，其余 Header 以等长数组交给 Provider。 */
class DownloadHeaderExtrasCodecTest {
    @Test
    fun `cookie is split from other headers regardless of case`() {
        // 小写 cookie 也要识别，否则会被当作普通 Header 传两次。
        val extras = DownloadHeaderExtrasCodec.encode(
            linkedMapOf("Referer" to "https://site.test/", "cookie" to "sid=1", "User-Agent" to "UA"),
        )
        assertEquals("sid=1", extras.cookie)
        // 其余 Header 保持原顺序，名称与值数组等长（Provider 对长度不一致直接拒绝）。
        assertEquals(listOf("Referer", "User-Agent"), extras.names)
        assertEquals(listOf("https://site.test/", "UA"), extras.values)
    }

    @Test
    fun `no headers encodes to empty extras`() {
        // 手动新建的任务没有来源页快照，Cookie 参数为空而不是空字符串。
        val extras = DownloadHeaderExtrasCodec.encode(emptyMap())
        assertNull(extras.cookie)
        assertEquals(emptyList<String>(), extras.names)
        assertEquals(emptyList<String>(), extras.values)
    }
}
