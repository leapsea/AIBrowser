package com.leapsea.aibrowser.ui.scan

import android.content.Context
import android.media.Image
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.sdkinternal.MlKitContext
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.TimeUnit

/**
 * ML Kit 条码识别：模型随 APK 打包、离线运行，能处理侧拍、倾斜、透视变形与局部破损的二维码和常见一维码。
 *
 * 只在 :scan 进程使用；该进程不注册 MlKitInitProvider，首次创建时自行初始化 ML Kit。
 * [decode] 会阻塞调用线程直到识别完成，必须在解码线程调用，且调用期间 Image 不能被关闭。
 */
internal class MlKitBarcodeFrameScanner(context: Context) : AutoCloseable {
    private val scanner: BarcodeScanner

    init {
        // 进程内只初始化一次；重复打开扫码页时复用已有上下文。
        MlKitContext.initializeIfNeeded(context.applicationContext)
        scanner = BarcodeScanning.getClient()
    }

    /** 返回第一个可读的结果；画面中没有条码时返回 null，识别出错时抛出异常交由调用方兜底。 */
    fun decode(image: Image, rotationDegrees: Int): String? {
        val input = InputImage.fromMediaImage(image, rotationDegrees)
        val barcodes = Tasks.await(scanner.process(input), DECODE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        // rawValue 是条码中的原始文本；二进制内容没有 rawValue 时退回可展示文本。
        return barcodes.firstNotNullOfOrNull { barcode ->
            barcode.rawValue?.takeIf(String::isNotBlank) ?: barcode.displayValue?.takeIf(String::isNotBlank)
        }
    }

    override fun close() = scanner.close()

    private companion object {
        // 单帧超时后放弃该帧，避免异常设备让解码线程长期阻塞。
        const val DECODE_TIMEOUT_MS = 2_000L
    }
}
