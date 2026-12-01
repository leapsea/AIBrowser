package com.leapsea.aibrowser.domain.webmedia

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebMediaPermissionPolicyTest {
    @Test
    fun `camera and microphone map to their minimum Android permissions`() {
        val resources = WebMediaPermissionPolicy.supportedResourcesOrNull(
            arrayOf(
                WebMediaResource.CAMERA.webViewResourceName,
                WebMediaResource.MICROPHONE.webViewResourceName,
            ),
        )

        assertEquals(linkedSetOf(WebMediaResource.CAMERA, WebMediaResource.MICROPHONE), resources)
        assertEquals(
            linkedSetOf("android.permission.CAMERA", "android.permission.RECORD_AUDIO"),
            WebMediaPermissionPolicy.androidPermissionNames(requireNotNull(resources)),
        )
        assertArrayEquals(
            arrayOf(
                "android.webkit.resource.VIDEO_CAPTURE",
                "android.webkit.resource.AUDIO_CAPTURE",
            ),
            WebMediaPermissionPolicy.webViewResourceNames(resources),
        )
    }

    @Test
    fun `unknown or empty WebView resources reject the entire request`() {
        // 混入未来新增资源时不能只看见摄像头就整单放行。
        assertNull(WebMediaPermissionPolicy.supportedResourcesOrNull(emptyArray()))
        assertNull(
            WebMediaPermissionPolicy.supportedResourcesOrNull(
                arrayOf(
                    WebMediaResource.CAMERA.webViewResourceName,
                    "android.webkit.resource.FUTURE_CAPTURE",
                ),
            ),
        )
    }

    @Test
    fun `only network origins can request capture devices`() {
        assertTrue(WebMediaPermissionPolicy.isAllowedWebOrigin("https://camera.example:8443"))
        assertTrue(WebMediaPermissionPolicy.isAllowedWebOrigin("http://192.168.1.8"))
        assertFalse(WebMediaPermissionPolicy.isAllowedWebOrigin("file:///sdcard/page.html"))
        assertFalse(WebMediaPermissionPolicy.isAllowedWebOrigin("content://provider/page"))
        assertFalse(WebMediaPermissionPolicy.isAllowedWebOrigin("aibrowser://home"))
        assertFalse(WebMediaPermissionPolicy.isAllowedWebOrigin("not a URI"))
    }
}
