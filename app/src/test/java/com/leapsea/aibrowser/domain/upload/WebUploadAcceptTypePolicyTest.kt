package com.leapsea.aibrowser.domain.upload

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 网页的 MIME 输入可能为空、混合或无效；只有明确图片请求才能改变采集路径。
 * 这些用例固定选择器分流边界，避免普通文件输入意外申请相机权限。
 */
class WebUploadAcceptTypePolicyTest {
    @Test
    fun `normalizes MIME wildcards comma lists and extensions`() {
        assertEquals(
            listOf("image/*", "application/pdf", "text/plain"),
            WebUploadAcceptTypePolicy.normalize(arrayOf(" IMAGE/*, .pdf ", "text/plain")),
        )
    }

    @Test
    fun `drops malformed values and bounds intent MIME list`() {
        val result = WebUploadAcceptTypePolicy.normalize(
            Array(24) { index -> if (index == 0) "../../private" else "application/x-type-$index" },
        )
        assertEquals(16, result.size)
        assertTrue(result.none { it.contains("..") })
    }

    @Test
    fun `routes only explicit image MIME requests to photo and capture flows`() {
        assertTrue(WebUploadAcceptTypePolicy.acceptsOnlyImages(listOf("image/*")))
        assertTrue(WebUploadAcceptTypePolicy.acceptsOnlyImages(listOf("image/png", "image/jpeg")))
        assertTrue(!WebUploadAcceptTypePolicy.acceptsOnlyImages(emptyList()))
        assertTrue(!WebUploadAcceptTypePolicy.acceptsOnlyImages(listOf("image/*", "application/pdf")))
    }
}
