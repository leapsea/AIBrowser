package com.leapsea.aibrowser.ui.scan

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.Image
import android.media.ImageReader
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Size
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.domain.scan.BarcodeFrameDecoder
import com.leapsea.aibrowser.ui.base.BaseChildActivity
import kotlin.math.abs
import kotlin.math.max

/**
 * 相机只在前台扫码页存活，识别帧仅在内存中使用，不保存照片或上传画面。
 * Camera2 回调回到主线程管理资源，Y 平面解码由单独线程串行执行。
 * 权限、相机设备、捕获会话与帧读取器分别按生命周期释放。
 * 页面返回或权限弹窗期间，代次校验阻止晚到帧触发导航。
 * 结果页是独立 Activity；扫码页只把用户确认的网址交回浏览页。
 * 识别优先使用 ML Kit（侧拍、倾斜、破损更稳），ML Kit 不可用或出错时回退到 ZXing。
 * 镜头不可用时保留重试入口，避免空白预览让用户误认为仍在扫描。
 */
class ScanActivity : BaseChildActivity() {
    private lateinit var preview: TextureView
    private lateinit var status: TextView
    private lateinit var retry: Button
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cameraManager by lazy { getSystemService(CameraManager::class.java) }
    private var decodeThread: HandlerThread? = null
    private var decodeHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var previewSurface: Surface? = null
    private var previewSize: Size? = null
    private var cameraOpening = false
    private var permissionPending = false
    private var permissionRequiresSettings = false
    @Volatile private var foreground = false
    @Volatile private var scanCompleted = false
    @Volatile private var generation = 0
    private var nextDecodeAt = 0L
    // 只在解码线程读取；创建失败时为 null，识别直接走 ZXing。
    private var mlKitScanner: MlKitBarcodeFrameScanner? = null
    // 识别帧需顺时针旋转的角度，由传感器安装方向与屏幕方向在主线程算出后交给解码线程。
    @Volatile private var frameRotationDegrees = 0
    // 从结果页返回后，镜头往往仍对着同一个码；该值在离开画面一段时间前不再打开结果页。
    @Volatile private var suppressedResult: String? = null
    @Volatile private var suppressedResultSeenAt = 0L

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        permissionPending = false
        // 运行时回调可能晚于设置页返回，因此最终状态以 PackageManager 为准。
        if (granted && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            permissionRequiresSettings = false
            startCameraIfReady()
        } else {
            permissionRequiresSettings = !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
            showRecoverableStatus(
                if (permissionRequiresSettings) R.string.scan_permission_settings_required
                else R.string.scan_permission_required,
            )
        }
    }

    private val resultLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        // 结果页选择打开网页时回传给浏览页并退出；其余情况（返回键、复制后返回）回到扫码界面继续识别。
        if (result.resultCode == RESULT_OK) {
            setResult(RESULT_OK, result.data)
            finish()
            return@registerForActivityResult
        }
        // 结果回调先于 onResume 分发；清除完成标记后由 onResume 或 Surface 回调重新打开相机。
        scanCompleted = false
        status.setText(R.string.scan_hint)
    }

    private val surfaceListener = object : TextureView.SurfaceTextureListener {
        // Surface 与 Activity 前台状态都满足时才会启动，防止视图尚未布局就打开相机。
        override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
            startCameraIfReady()
        }

        override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
            previewSize?.let(::configurePreviewTransform)
        }

        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
            closeCamera()
            return true
        }

        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setChildContentView(R.layout.activity_scan, R.string.scan_title)
        preview = findViewById(R.id.scan_preview)
        status = findViewById(R.id.scan_status)
        retry = findViewById(R.id.scan_retry)
        retry.setOnClickListener {
            if (permissionRequiresSettings) {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            } else startCameraIfReady()
        }
        preview.surfaceTextureListener = surfaceListener
        mlKitScanner = runCatching { MlKitBarcodeFrameScanner(this) }.getOrNull()
    }

    override fun onDestroy() {
        runCatching { mlKitScanner?.close() }
        mlKitScanner = null
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        // 每次前台会话单独持有解码线程，暂停后不会继续读取旧 ImageReader。
        decodeThread = HandlerThread("barcode-decoder").apply { start() }
        decodeHandler = Handler(requireNotNull(decodeThread).looper)
        startCameraIfReady()
    }

    override fun onPause() {
        // 代次先失效，再关闭相机；晚到的解码结果不能打开后台页面。
        foreground = false
        generation++
        closeCamera()
        decodeThread?.quitSafely()
        decodeThread = null
        decodeHandler = null
        super.onPause()
    }

    /** 同时核对预览 Surface、权限和请求状态，多个生命周期回调可安全重复调用。 */
    private fun startCameraIfReady() {
        if (!foreground || scanCompleted || !preview.isAvailable || cameraOpening || cameraDevice != null) return
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            // 用户选择永久拒绝后，重试转到系统设置，不制造循环的权限弹窗。
            if (permissionRequiresSettings) {
                showRecoverableStatus(R.string.scan_permission_settings_required)
                return
            }
            if (!permissionPending) {
                permissionPending = true
                permissionLauncher.launch(Manifest.permission.CAMERA)
            }
            return
        }
        permissionRequiresSettings = false
        openCamera()
    }

    /** 先选后置镜头；仅前置镜头的设备仍可完成扫码。 */
    @SuppressLint("MissingPermission") // 仅由权限检查通过的 startCameraIfReady 调用。
    private fun openCamera() {
        val cameraId = runCatching {
            cameraManager.cameraIdList.firstOrNull { id ->
                cameraManager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
            } ?: cameraManager.cameraIdList.firstOrNull()
        }.getOrNull() ?: run {
            showRecoverableStatus(R.string.scan_camera_unavailable)
            return
        }
        val token = ++generation
        cameraOpening = true
        // CameraDevice 回调绑定主线程，避免与 onPause 的关闭路径并发改写句柄。
        runCatching {
            cameraManager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraOpening = false
                    // openCamera 是异步的，旧页面即使拿到设备也必须立刻关闭。
                    if (!isCurrent(token)) { camera.close(); return }
                    cameraDevice = camera
                    configureCamera(cameraId, camera, token)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    if (isCurrent(token)) showRecoverableStatus(R.string.scan_camera_unavailable)
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    if (isCurrent(token)) showRecoverableStatus(R.string.scan_camera_unavailable)
                }
            }, mainHandler)
        }.onFailure {
            cameraOpening = false
            showRecoverableStatus(R.string.scan_camera_unavailable)
        }
    }

    /**
     * 识别帧选接近 720p 的 YUV 尺寸，兼顾小码识别与离线成本；预览单独选同宽高比、不超过 1080p 的最大尺寸，
     * 两路画面比例一致，屏幕上看到的取景与识别帧覆盖的范围相同。
     */
    private fun configureCamera(cameraId: String, camera: CameraDevice, token: Int) {
        val output = runCatching {
            val map = cameraManager.getCameraCharacteristics(cameraId)
                .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: error("No camera output map")
            val yuvSizes = map.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
            val textureSizes = map.getOutputSizes(SurfaceTexture::class.java).orEmpty()
            val common = yuvSizes.filter { yuv -> textureSizes.any { it.width == yuv.width && it.height == yuv.height } }
            // 部分设备不提供完全相同的尺寸，退回各自最接近的预览输出。
            val size = (common.ifEmpty { yuvSizes.toList() })
                .minByOrNull { abs(it.width.toLong() * it.height - TARGET_FRAME_PIXELS) }
                ?: error("No YUV output")
            val displaySize = textureSizes
                .filter { it.width.toLong() * size.height == it.height.toLong() * size.width }
                .filter { it.width.toLong() * it.height <= MAX_PREVIEW_PIXELS }
                .maxByOrNull { it.width.toLong() * it.height }
                ?: textureSizes.firstOrNull { it.width == size.width && it.height == size.height }
                ?: textureSizes.minByOrNull { abs(it.width.toLong() * it.height - size.width.toLong() * size.height) }
                ?: error("No preview output")
            size to displaySize
        }.getOrElse {
            showRecoverableStatus(R.string.scan_camera_unavailable)
            return
        }
        val (analysisSize, displaySize) = output
        previewSize = displaySize
        frameRotationDegrees = frameRotation(cameraId)
        // SurfaceTexture 使用实际预览尺寸，避免全屏容器直接拉伸相机缓冲区。
        val texture = preview.surfaceTexture ?: run {
            showRecoverableStatus(R.string.scan_camera_unavailable)
            return
        }
        texture.setDefaultBufferSize(displaySize.width, displaySize.height)
        configurePreviewTransform(displaySize)
        previewSurface = Surface(texture)
        val reader = ImageReader.newInstance(
            analysisSize.width, analysisSize.height, ImageFormat.YUV_420_888, MAX_IMAGES,
        )
        // 队列只容纳两帧；后台解码忙时相机不会无限持有未关闭的 Image。
        imageReader = reader
        // ImageReader 在独立线程回调；只保留最新帧，避免用户移动时处理积压画面。
        reader.setOnImageAvailableListener({ source -> decodeFrame(source, token) }, decodeHandler)
        val targets = listOf(requireNotNull(previewSurface), reader.surface)
        @Suppress("DEPRECATION")
        runCatching {
            camera.createCaptureSession(targets, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(configured: CameraCaptureSession) {
                    // 会话创建完成前 Activity 可能已暂停，不能重启已经关闭的相机。
                    if (!isCurrent(token)) { configured.close(); return }
                    session = configured
                    runCatching {
                        val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            targets.forEach(::addTarget)
                            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                        }
                        configured.setRepeatingRequest(request.build(), null, decodeHandler)
                        // 可见状态只在相机真正开始连续取帧后恢复。
                        status.setText(R.string.scan_hint)
                        retry.visibility = View.GONE
                    }.onFailure { showRecoverableStatus(R.string.scan_camera_unavailable) }
                }

                override fun onConfigureFailed(configured: CameraCaptureSession) {
                    configured.close()
                    if (isCurrent(token)) showRecoverableStatus(R.string.scan_camera_unavailable)
                }
            }, mainHandler)
        }.onFailure { showRecoverableStatus(R.string.scan_camera_unavailable) }
    }

    /** 读取亮度平面并限频解码；识别文本只回传主线程，不跨线程触碰视图。 */
    private fun decodeFrame(reader: ImageReader, token: Int) {
        val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return
        image.use { frame ->
            if (!isCurrent(token)) return
            val now = SystemClock.elapsedRealtime()
            // 解码可能比摄像头帧率慢，250ms 节流与 acquireLatestImage 配合丢弃旧帧。
            if (now < nextDecodeAt) return
            nextDecodeAt = now + DECODE_INTERVAL_MS
            // ML Kit 正常返回（含“没有条码”）时不再重复跑 ZXing；只有它不可用或出错时才兜底。
            val mlKit = mlKitScanner?.let { scanner -> runCatching { scanner.decode(frame, frameRotationDegrees) } }
            val candidate = (if (mlKit?.isSuccess == true) mlKit.getOrNull() else decodeWithZxing(frame))
                ?.takeIf { it.isNotBlank() && it.length <= ScanResultActivity.MAX_RESULT_LENGTH }
            val suppressed = suppressedResult
            if (suppressed != null) {
                // 仍看到刚展示过的码就刷新时间；未识别到任何码且已离开足够久才解除，单帧漏检不会误解除。
                if (candidate == suppressed) {
                    suppressedResultSeenAt = now
                    return
                }
                if (candidate == null && now - suppressedResultSeenAt < SAME_RESULT_RELEASE_MS) return
                suppressedResult = null
            }
            val decoded = candidate ?: return
            mainHandler.post {
                // 结果页只由仍可见的当前会话打开，杜绝暂停后弹出旧结果。
                if (!isCurrent(token)) return@post
                scanCompleted = true
                suppressedResult = decoded
                suppressedResultSeenAt = SystemClock.elapsedRealtime()
                // 先释放摄像头再进入结果页，系统权限和传感器不会随结果页驻留。
                closeCamera()
                runCatching { resultLauncher.launch(
                    Intent(this, ScanResultActivity::class.java)
                        .putExtra(ScanResultActivity.EXTRA_RESULT, decoded),
                ) }.onFailure {
                    scanCompleted = false
                    // 结果页未能打开，用户重试时不应屏蔽同一个码。
                    suppressedResult = null
                    showRecoverableStatus(R.string.scan_result_unavailable)
                }
            }
        }
    }

    /** ZXing 兜底：Y 平面可能有行填充或像素步长，先收敛为连续灰度数组再解码。 */
    private fun decodeWithZxing(frame: Image): String? = runCatching {
        val plane = frame.planes[0]
        val luma = ByteArray(frame.width * frame.height)
        for (y in 0 until frame.height) for (x in 0 until frame.width) {
            luma[y * frame.width + x] = plane.buffer.get(y * plane.rowStride + x * plane.pixelStride)
        }
        BarcodeFrameDecoder.decode(luma, frame.width, frame.height)
    }.getOrNull()

    /** 后置镜头：帧需旋转 = 传感器安装角 - 屏幕旋转角；前置镜头方向相反。 */
    private fun frameRotation(cameraId: String): Int {
        val characteristics = runCatching { cameraManager.getCameraCharacteristics(cameraId) }.getOrNull() ?: return 0
        val sensor = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
        val display = when (preview.display?.rotation ?: Surface.ROTATION_0) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        val front = characteristics.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        return if (front) (sensor + display) % 360 else (sensor - display + 360) % 360
    }

    /**
     * 按相机缓冲区的真实宽高比居中裁剪铺满预览区域，避免把 4:3/16:9 画面拉伸成屏幕比例
     * （正方形二维码曾因此显示为长方形）。只影响显示；扫码解码读取独立的 YUV 帧，不依赖此矩阵。
     */
    private fun configurePreviewTransform(size: Size) {
        val rotation = preview.display?.rotation ?: Surface.ROTATION_0
        val width = preview.width.toFloat()
        val height = preview.height.toFloat()
        if (width <= 0f || height <= 0f) return
        val matrix = Matrix()
        val viewRect = RectF(0f, 0f, width, height)
        if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) {
            // 横屏：先把缓冲区映射回视图并按长边铺满，再抵消显示旋转。
            val bufferRect = RectF(0f, 0f, size.height.toFloat(), size.width.toFloat())
            bufferRect.offset(viewRect.centerX() - bufferRect.centerX(), viewRect.centerY() - bufferRect.centerY())
            matrix.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL)
            val scale = max(height / size.height, width / size.width)
            matrix.postScale(scale, scale, viewRect.centerX(), viewRect.centerY())
            matrix.postRotate(90f * (rotation - 2), viewRect.centerX(), viewRect.centerY())
        } else {
            // 竖屏：后置传感器横向安装，系统已把画面转正，显示内容的宽高与缓冲区尺寸互换。
            val contentWidth = size.height.toFloat()
            val contentHeight = size.width.toFloat()
            val scale = max(width / contentWidth, height / contentHeight)
            // TextureView 默认把内容拉伸到视图大小，这里换算回等比缩放后的尺寸并居中裁剪。
            matrix.setScale(
                contentWidth * scale / width,
                contentHeight * scale / height,
                viewRect.centerX(),
                viewRect.centerY(),
            )
            if (rotation == Surface.ROTATION_180) matrix.postRotate(180f, viewRect.centerX(), viewRect.centerY())
        }
        preview.setTransform(matrix)
    }

    private fun isCurrent(token: Int): Boolean = foreground && !scanCompleted && generation == token

    /** 错误只关闭当前会话，保留页面供用户重试或返回浏览器。 */
    private fun showRecoverableStatus(messageRes: Int) {
        generation++
        closeCamera()
        status.setText(messageRes)
        retry.setText(if (permissionRequiresSettings) R.string.scan_open_settings else R.string.scan_retry)
        retry.visibility = View.VISIBLE
    }

    /** 允许生命周期、Surface 销毁和错误回调重复调用的幂等资源释放。 */
    private fun closeCamera() {
        // 关闭顺序使 ImageReader 不再接收新帧，最后释放 TextureView 对应的 Surface。
        runCatching { session?.stopRepeating() }
        runCatching { session?.close() }
        session = null
        runCatching { cameraDevice?.close() }
        cameraDevice = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { previewSurface?.release() }
        previewSurface = null
        cameraOpening = false
    }

    private companion object {
        // 识别帧约 720p：小尺寸或远距离二维码仍有足够像素，ML Kit 官方建议不低于此分辨率。
        const val TARGET_FRAME_PIXELS = 1280L * 720L
        // 预览上限 1080p：足够清晰，同时避免高分辨率预览拖慢低端设备。
        const val MAX_PREVIEW_PIXELS = 1920L * 1080L
        const val MAX_IMAGES = 2
        const val DECODE_INTERVAL_MS = 250L
        // 同一结果需连续约 1 秒不在画面中才可再次打开，避免返回扫码界面后立即重复弹出。
        const val SAME_RESULT_RELEASE_MS = 1_000L
    }
}
