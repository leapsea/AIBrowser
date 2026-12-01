package com.leapsea.aibrowser.data.download.tasks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersistentTransferPolicyTest {
    @Test
    fun `512 MiB boundary is inclusive and one byte above rejects`() {
        // 纯数值策略验证精确边界，避免单元测试为边界条件分配 512 MiB 内存。
        assertTrue(PersistentTransferPolicy.isAllowedResponseLength(PersistentTransferPolicy.MAX_FILE_BYTES))
        assertFalse(PersistentTransferPolicy.isAllowedResponseLength(PersistentTransferPolicy.MAX_FILE_BYTES + 1L))
        assertTrue(PersistentTransferPolicy.isSegmentableLength(PersistentTransferPolicy.MAX_FILE_BYTES))
        assertFalse(PersistentTransferPolicy.isSegmentableLength(0L))
        // 零字节只允许单连接完成，不能构造 start>end 的 Range。
    }

    @Test
    fun `only stable strong entity tag is accepted`() {
        // OWS 可以规范化，但弱标记、控制字符和未引号值不能绑定多段实体。
        assertEquals("\"v1\"", PersistentTransferPolicy.strongEtag(" \"v1\"\t"))
        assertNull(PersistentTransferPolicy.strongEtag("W/\"v1\""))
        assertNull(PersistentTransferPolicy.strongEtag("\"bad\u0000tag\""))
        assertNull(PersistentTransferPolicy.strongEtag("unquoted"))
    }

    @Test
    fun `content range must match requested interval and total`() {
        // 起止错一字节与未知总长分别覆盖重叠写入和无法验证整体大小的响应。
        assertTrue(PersistentTransferPolicy.matchesContentRange("bytes 0-9/20", 0, 9, 20))
        assertFalse(PersistentTransferPolicy.matchesContentRange("bytes 0-10/20", 0, 9, 20))
        assertFalse(PersistentTransferPolicy.matchesContentRange("bytes 0-9/*", 0, 9, 20))
        // 只有完全匹配的十进制闭区间可进入 RandomAccessFile 写入。
    }
}
