package com.leapsea.aibrowser.ui.browser

import android.app.Activity
import android.Manifest
import android.content.ContentResolver
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import com.leapsea.aibrowser.BuildConfig
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.domain.navigation.ActivityResultRequestGate
import com.leapsea.aibrowser.domain.upload.WebUploadAcceptTypePolicy
import java.io.File

/**
 * 网页单文件上传的 Activity 适配器；按网页 MIME 与 capture 参数选择文件或相机。
 * ViewModel 只保留槽位身份，控制器销毁后不把 WebView 回调交给重建的页面。
 * 文档 URI 仅使用本次只读授权；拍照输出限定在应用缓存的独立目录。
 */
class WebUploadCoordinator(
    private val activity: ComponentActivity,
    private val results: ActivityResultRequestGate,
    private val cameraPermissionResults: ActivityResultRequestGate,
    private val launchPicker: (Intent) -> Unit,
    private val requestCameraPermission: () -> Unit,
    private val isSourceCurrent: (String, WebView, String?) -> Boolean,
    private val showMessage: (Int) -> Unit,
) {
    private var pending: PendingUpload? = null
    private var inFlightCapture: CameraOutput? = null

    fun show(
        tabId: String,
        webView: WebView,
        callback: ValueCallback<Array<Uri>>,
        params: WebChromeClient.FileChooserParams,
    ): Boolean {
        // 网页只能有一个待上传回调；来源失效时先终结旧请求。
        // 系统槽位独立保留，避免取消页面后新请求收到旧文件。
        cancel()
        if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
            !isSourceCurrent(tabId, webView, webView.url)
        ) {
            callback.onReceiveValue(null)
            return true
        }
        // multiple 仍按既有单文件产品合同处理，保存和目录模式不会扩大上传权限。
        if (params.mode != WebChromeClient.FileChooserParams.MODE_OPEN &&
            params.mode != WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE
        ) {
            callback.onReceiveValue(null)
            showMessage(R.string.web_upload_mode_unsupported)
            return true
        }
        // ID 只表示回调归属，不携带 URL 或文件 URI。
        val requestId = results.newRequestId()
        // accept 由纯策略规范化，网页不能直接注入任意 Intent 参数。
        val acceptedTypes = WebUploadAcceptTypePolicy.normalize(params.acceptTypes)
        val imageOnly = WebUploadAcceptTypePolicy.acceptsOnlyImages(acceptedTypes)
        // 调试包只记录分流条件，便于在设备上确认网站是否真的传入 capture；不记录来源和文件。
        Log.d(UPLOAD_PROBE_TAG, "mode=${params.mode} imageOnly=$imageOnly capture=${params.isCaptureEnabled}")

        pending = PendingUpload(requestId, tabId, webView, webView.url, callback)
        if (params.isCaptureEnabled && imageOnly) {
            // 系统权限仅在网页明确请求图片采集时申请；普通相册不需要媒体库权限。
            if (activity.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                launchCamera(requestId)
            } else if (cameraPermissionResults.tryLaunch(requestId)) {
                runCatching { requestCameraPermission() }.onFailure {
                    cameraPermissionResults.launchFailed(requestId)
                    cancel()
                    showMessage(R.string.web_upload_camera_unavailable)
                }
            } else {
                cancel()
            }
            return true
        }
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = acceptedTypes.singleOrNull() ?: "*/*"
            if (acceptedTypes.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, acceptedTypes.toTypedArray())
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // 初始目录只是系统建议；用户和文档提供方仍可选择任意可用位置。
            initialDocumentUri(imageOnly)?.let { putExtra(DocumentsContract.EXTRA_INITIAL_URI, it) }
        }
        if (!results.tryLaunch(requestId)) {
            cancel()
            return true
        }
        // 先登记归属再 launch，覆盖同步完成或同步抛错的 Activity Result 实现。
        runCatching { launchPicker(intent) }.onFailure {
            // 同步 launch 失败没有未来回调；只有此时可以主动释放系统槽位。
            results.launchFailed(requestId)
            cancel()
            showMessage(R.string.web_upload_picker_unavailable)
        }
        return true
    }

    /** 旧权限结果即使晚到，也只能消费自己的槽位，不能替新页面启动相机。 */
    fun onCameraPermissionResult(@Suppress("UNUSED_PARAMETER") granted: Boolean) {
        val requestId = cameraPermissionResults.consumeResult() ?: return
        val request = pending?.takeIf { it.id == requestId } ?: return
        if (!isRequestCurrent(request)) {
            cancel()
            return
        }
        if (activity.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            cancel()
            showMessage(R.string.web_upload_camera_permission_denied)
            return
        }
        launchCamera(requestId)
    }

    private fun launchCamera(requestId: Long) {
        val request = pending?.takeIf { it.id == requestId } ?: return
        if (!isRequestCurrent(request) || !results.tryLaunch(requestId)) {
            cancel()
            return
        }
        val output = runCatching {
            val directory = File(activity.cacheDir, CAMERA_CACHE_DIRECTORY).apply { mkdirs() }
            // 成功上传后 WebView 可能延迟读取，旧照片只在下一次拍照时按保留期回收。
            val expireBefore = System.currentTimeMillis() - CAMERA_CACHE_RETENTION_MILLIS
            directory.listFiles()?.forEach { oldFile ->
                if (oldFile.isFile && oldFile.name.startsWith(CAMERA_FILE_PREFIX) &&
                    oldFile.name.endsWith(CAMERA_FILE_SUFFIX) && oldFile.lastModified() < expireBefore
                ) oldFile.delete()
            }
            val file = File.createTempFile(CAMERA_FILE_PREFIX, CAMERA_FILE_SUFFIX, directory)
            try {
                CameraOutput(file, FileProvider.getUriForFile(
                    activity, "${activity.packageName}.diagnostics.fileprovider", file,
                ))
            } catch (error: Exception) {
                file.delete()
                throw error
            }
        }.getOrNull()
        if (output == null) {
            results.launchFailed(requestId)
            cancel()
            showMessage(R.string.web_upload_camera_unavailable)
            return
        }
        val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(MediaStore.EXTRA_OUTPUT, output.uri)
            clipData = ClipData.newRawUri(null, output.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        // 输出 URI 先与系统请求绑定；取消网页时仍等相机返回后清理，避免写入途中删文件。
        inFlightCapture = output
        runCatching { launchPicker(intent) }.onFailure {
            inFlightCapture = null
            output.file.delete()
            results.launchFailed(requestId)
            cancel()
            showMessage(R.string.web_upload_camera_unavailable)
        }
    }

    fun onResult(resultCode: Int, data: Intent?) {
        // 结果先消费原系统槽位，再匹配仍存活的网页请求。
        // Activity 重建后没有旧网页回调，结果自然丢弃。
        val requestId = results.consumeResult() ?: return
        val capture = inFlightCapture.also { inFlightCapture = null }
        val request = pending?.takeIf { it.id == requestId } ?: run {
            capture?.file?.delete()
            return
        }
        pending = null
        // 同一 Tab 的新文档不能继承前一文档选择的文件。
        val selected = if (resultCode == Activity.RESULT_OK && isRequestCurrent(request)) {
            if (capture == null) validatedUri(data)
            else capture.takeIf { it.file.isFile && it.file.length() > 0L }?.uri
        } else null
        val delivered = runCatching { request.callback.onReceiveValue(selected?.let { arrayOf(it) }) }.isSuccess
        // WebView 异步读取成功拍摄的文件；其余输出无需等待缓存回收。
        if (capture != null && (selected == null || !delivered)) capture.file.delete()
        if (resultCode == Activity.RESULT_OK && selected == null) showMessage(R.string.web_upload_result_rejected)
    }

    /** 页面导航、Tab 回收和 Activity 销毁撤销网页回调，旧选择器仍占用原结果槽位。 */
    fun cancel(tabId: String? = null) {
        val request = pending ?: return
        if (tabId != null && request.tabId != tabId) return
        pending = null
        runCatching { request.callback.onReceiveValue(null) }
    }

    private fun isRequestCurrent(request: PendingUpload): Boolean =
        !activity.isDestroyed && isSourceCurrent(request.tabId, request.webView, request.pageUrl)

    private fun initialDocumentUri(imageOnly: Boolean): Uri? {
        // Android 10 起从主存储卷取得实际文档根；旧版使用平台外部存储文档根提示。
        val root = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val treeIntent = activity.getSystemService(StorageManager::class.java)
                    .primaryStorageVolume.createOpenDocumentTreeIntent()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    treeIntent.getParcelableExtra(DocumentsContract.EXTRA_INITIAL_URI, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    treeIntent.getParcelableExtra<Uri>(DocumentsContract.EXTRA_INITIAL_URI)
                }
            }.getOrNull()
        } else null
        val rootUri = root ?: DocumentsContract.buildRootUri(EXTERNAL_STORAGE_AUTHORITY, PRIMARY_ROOT_ID)
        // ExternalStorageProvider 的目录 ID 是建议位置；设备不识别时 DocumentsUI 自行回退。
        val rootId = runCatching { DocumentsContract.getRootId(rootUri) }.getOrNull() ?: return rootUri
        return DocumentsContract.buildDocumentUri(
            requireNotNull(rootUri.authority),
            if (imageOnly) "$rootId:${Environment.DIRECTORY_DCIM}/Camera" else "$rootId:",
        )
    }

    private fun validatedUri(data: Intent?): Uri? {
        val result = data ?: return null
        // 系统返回的授权位也必须明确可读，不能只凭 content scheme 放行。
        if (result.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0) return null
        val candidates = linkedSetOf<Uri>()
        result.data?.let(candidates::add)
        result.clipData?.let { clip ->
            repeat(clip.itemCount) { index -> clip.getItemAt(index).uri?.let(candidates::add) }
        }
        // 合并 data 与 ClipData 后去重，仍只允许一个文件。
        val uri = candidates.singleOrNull()
            ?.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT && !it.authority.isNullOrBlank() }
            ?: return null
        // 不信任第三方选择器，拒绝应用自身 Provider，避免向网页暴露内部文件。
        @Suppress("DEPRECATION")
        val provider = activity.packageManager.resolveContentProvider(requireNotNull(uri.authority), 0)
        if (provider?.applicationInfo?.uid == activity.applicationInfo.uid) return null
        // 真正打开只读描述符验证可访问性；use 立即关闭，不保留文件句柄。
        // 校验失败返回 null，由网页自行呈现取消，不扩展授权重试。
        return uri.takeIf {
            runCatching { activity.contentResolver.openFileDescriptor(uri, "r")?.use { true } == true }
                .getOrDefault(false)
        }
    }

    private data class PendingUpload(
        val id: Long,
        val tabId: String,
        val webView: WebView,
        val pageUrl: String?,
        val callback: ValueCallback<Array<Uri>>,
    )

    private data class CameraOutput(val file: File, val uri: Uri)

    private companion object {
        const val UPLOAD_PROBE_TAG = "AIBrowserUpload"
        const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
        const val PRIMARY_ROOT_ID = "primary"
        const val CAMERA_CACHE_DIRECTORY = "web-upload-camera"
        const val CAMERA_FILE_PREFIX = "capture-"
        const val CAMERA_FILE_SUFFIX = ".jpg"
        const val CAMERA_CACHE_RETENTION_MILLIS = 24L * 60L * 60L * 1000L
    }
}
