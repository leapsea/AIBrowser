package com.leapsea.aibrowser.domain.scan

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer

/**
 * 直接解码相机 Y 平面，不构造 Bitmap，也不复制图像到持久目录。
 * 相机流随设备方向变化，原帧失败后依次尝试其余三个正交方向。
 * 实例无共享解码器状态，可在相机会话更换工作线程后继续调用。
 */
object BarcodeFrameDecoder {
    private val hints = mapOf(DecodeHintType.TRY_HARDER to true)

    fun decode(luma: ByteArray, width: Int, height: Int): String? {
        if (width <= 0 || height <= 0 || width.toLong() * height > luma.size) return null
        val reader = MultiFormatReader().apply { setHints(hints) }
        fun attempt(pixels: ByteArray, frameWidth: Int, frameHeight: Int): String? {
            val source = PlanarYUVLuminanceSource(
                pixels, frameWidth, frameHeight, 0, 0, frameWidth, frameHeight, false,
            )
            return try {
                reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
            } catch (_: ReaderException) {
                null
            } finally {
                reader.reset()
            }
        }

        attempt(luma, width, height)?.let { return it }
        // 旋转后的每个字节仍对应一个灰度像素，避免颜色转换和重复压缩。
        val clockwise = ByteArray(width * height)
        val upsideDown = ByteArray(width * height)
        val counterClockwise = ByteArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val pixel = luma[y * width + x]
                clockwise[x * height + height - 1 - y] = pixel
                upsideDown[(height - 1 - y) * width + width - 1 - x] = pixel
                counterClockwise[(width - 1 - x) * height + y] = pixel
            }
        }
        return attempt(clockwise, height, width)
            ?: attempt(upsideDown, width, height)
            ?: attempt(counterClockwise, height, width)
    }
}
