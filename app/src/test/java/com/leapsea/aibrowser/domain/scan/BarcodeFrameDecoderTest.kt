package com.leapsea.aibrowser.domain.scan

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 用实际二维码矩阵验证离线解码与旋转后的相机帧。
 * 直接构造 Y 平面，测试无需相机权限、设备或网络。
 */
class BarcodeFrameDecoderTest {
    @Test
    fun `decodes QR text from upright and rotated luminance planes`() {
        val value = "https://example.com/scanned"
        val width = 320
        val height = 240
        val code = QRCodeWriter().encode(value, BarcodeFormat.QR_CODE, width, height)
        val upright = ByteArray(width * height) { index ->
            if (code[index % width, index / width]) 0 else 0xff.toByte()
        }
        val rotated = ByteArray(width * height)
        // 传感器方向变化时仅旋转灰度平面，不依赖预览 TextureView 的矩阵。
        for (y in 0 until height) for (x in 0 until width) {
            rotated[x * height + height - 1 - y] = upright[y * width + x]
        }
        assertEquals(value, BarcodeFrameDecoder.decode(upright, width, height))
        assertEquals(value, BarcodeFrameDecoder.decode(rotated, height, width))
    }
}
