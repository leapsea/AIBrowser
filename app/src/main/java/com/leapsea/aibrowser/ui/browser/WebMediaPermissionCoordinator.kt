package com.leapsea.aibrowser.ui.browser

import android.app.AlertDialog
import android.content.pm.PackageManager
import android.webkit.PermissionRequest
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.domain.webmedia.WebMediaPermissionPolicy
import com.leapsea.aibrowser.domain.webmedia.WebMediaResource
import com.leapsea.aibrowser.domain.webmedia.WebMediaPermissionSession
import com.leapsea.aibrowser.domain.navigation.ActivityResultRequestGate

/**
 * 串联网页来源确认、Android 运行时权限和 WebView 资源授权。
 *
 * 权限只保存在当前 Activity/WebView 生命周期；不写入站点设置，也不会让后台 Tab 弹窗。
 * 每次只处理一个请求，新请求会拒绝旧请求，防止系统权限回调授予错误页面。
 */
class WebMediaPermissionCoordinator(
    private val activity: ComponentActivity,
    runtimeResults: ActivityResultRequestGate,
    private val launchRuntimePermissions: (Array<String>) -> Unit,
    private val isRequestContextValid: (tabId: String, webView: WebView, pageUrl: String?) -> Boolean,
    private val onIndicatorStateChanged: (
        tabId: String,
        resources: Set<WebMediaResource>,
        emphasized: Set<WebMediaResource>,
    ) -> Unit,
    private val onRuntimePermissionDenied: () -> Unit,
) {
    private val session = WebMediaPermissionSession(runtimeResults)
    private val approvedResourcesByTab = mutableMapOf<String, LinkedHashSet<WebMediaResource>>()
    private var pendingRequest: PendingRequest? = null
    private var confirmationDialog: AlertDialog? = null

    /**
     * 只接收平台明确命名的音视频资源，并在弹框前固定 Tab、WebView 与页面 URL。
     * 来源确认早于 Android 权限申请，避免系统已经授权应用后其他站点被静默放行。
     */
    fun onPermissionRequest(tabId: String, webView: WebView, request: PermissionRequest) {
        val resources = WebMediaPermissionPolicy.supportedResourcesOrNull(request.resources)
        val pageUrl = webView.url
        if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || resources == null ||
            !WebMediaPermissionPolicy.isAllowedWebOrigin(request.origin.toString()) ||
            !isRequestContextValid(tabId, webView, pageUrl)
        ) {
            deny(request)
            return
        }

        cancelPendingRequest()
        // 来源确认与系统权限共用请求身份，但只有来源确认存活于本控制器。
        val requestId = session.begin()
        pendingRequest = PendingRequest(requestId, tabId, webView, pageUrl, request, resources)
        publish(tabId, resources)
        showConfirmation(requestId, request, resources)
    }

    /** WebView 取消在途请求时不再回调 deny，但必须关闭应用侧确认界面。 */
    fun onPermissionRequestCanceled(request: PermissionRequest) {
        if (pendingRequest?.request !== request) return
        cancelPendingRequest(respondToWebView = false)
    }

    /**
     * Activity Result 返回后重新读取系统最终状态，不依赖回调 Map 是否包含此前已授权项。
     * 摄像头与麦克风被同一次网页请求组合时必须全部通过，否则整单拒绝。
     */
    fun onRuntimePermissionResult(@Suppress("UNUSED_PARAMETER") result: Map<String, Boolean>) {
        // consume 只能返回原发起者；替换请求不能借用旧系统回调。
        val requestId = session.completeRuntime() ?: return
        val pending = pendingRequest?.takeIf { it.id == requestId } ?: return
        // 系统回调的 map 可省略已授权项，因此按当前实际权限状态确认组合请求。
        val allGranted = WebMediaPermissionPolicy.androidPermissionNames(pending.resources).all {
            activity.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
        }
        // 仅当前有效申请收到拒绝提示，过期回调不会干扰新页面。
        if (!allGranted) onRuntimePermissionDenied()
        finishPendingRequest(requestId, grant = allGranted)
    }

    /** 系统权限弹框通常只暂停宿主；真正不可见后撤销网页授权而保留旧系统结果身份。 */
    fun onHostStopped() = cancelPendingRequest()

    /** 完整页面导航会停止旧媒体流，地址栏不继承上一文档的权限状态。 */
    fun onPageNavigationStarted(tabId: String) {
        if (pendingRequest?.tabId == tabId) cancelPendingRequest()
        approvedResourcesByTab.remove(tabId)
        publish(tabId)
    }

    /** SPA 位置变化不声明媒体已停止，但会作废仍在等待用户决定的旧页面请求。 */
    fun onPageLocationChanged(tabId: String) {
        if (pendingRequest?.tabId == tabId) cancelPendingRequest()
    }

    /** 用户离开请求来源 Tab 时立即拒绝，防止回切后旧弹框授权新页面。 */
    fun onTabSelected(tabId: String) {
        pendingRequest?.takeIf { it.tabId != tabId }?.let { cancelPendingRequest() }
    }

    fun onTabClosed(tabId: String) = clearTab(tabId)

    fun onWebViewReleased(tabId: String) = clearTab(tabId)

    /** 地址栏同时展示待确认与已经批准的资源，但两类状态都不持久化。 */
    fun resourcesFor(tabId: String): Set<WebMediaResource> {
        val resources = linkedSetOf<WebMediaResource>()
        resources += approvedResourcesByTab[tabId].orEmpty()
        pendingRequest?.takeIf { it.tabId == tabId }?.let { resources += it.resources }
        return resources
    }

    /** Activity 结束前先响应在途 WebView 请求，再释放页面级状态。 */
    fun destroy() {
        cancelPendingRequest()
        approvedResourcesByTab.clear()
    }

    /**
     * 弹框展示 PermissionRequest 提供的真实请求来源；iframe 请求不会伪装成顶层域名。
     * 返回键和触摸外部区域与显式“拒绝”保持相同结果。
     */
    private fun showConfirmation(
        requestId: Long,
        request: PermissionRequest,
        resources: Set<WebMediaResource>,
    ) {
        val resourceLabel = activity.getString(
            when (resources) {
                setOf(WebMediaResource.CAMERA) -> R.string.web_media_camera
                setOf(WebMediaResource.MICROPHONE) -> R.string.web_media_microphone
                else -> R.string.web_media_camera_and_microphone
            },
        )
        val origin = request.origin.host.orEmpty().ifBlank { request.origin.toString() }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.web_media_permission_title, resourceLabel))
            .setMessage(activity.getString(R.string.web_media_permission_message, origin))
            .setNegativeButton(R.string.web_media_permission_deny) { _, _ ->
                finishPendingRequest(requestId, grant = false)
            }
            .setPositiveButton(R.string.web_media_permission_allow) { _, _ ->
                continueWithRuntimePermission(requestId, request)
            }
            .create()
        dialog.setOnCancelListener {
            finishPendingRequest(requestId, grant = false)
        }
        confirmationDialog = dialog
        runCatching(dialog::show).onFailure {
            finishPendingRequest(requestId, grant = false)
        }
    }

    /** 来源确认通过后只申请缺失项，已授权项不会重复触发系统弹框。 */
    private fun continueWithRuntimePermission(requestId: Long, request: PermissionRequest) {
        // 对话框按钮固定原请求身份，即使 UI 回调迟到也不能确认新请求。
        val pending = pendingRequest?.takeIf { it.id == requestId && it.request === request } ?: return
        // 确认身份先通过纯状态机检查，再继续访问绑定的 WebView。
        if (!session.confirmSite(requestId)) return
        // 正向按钮由平台关闭弹框；清除引用避免稍后误关闭其他请求的对话框。
        confirmationDialog = null
        if (!isRequestContextValid(pending.tabId, pending.webView, pending.pageUrl)) {
            finishPendingRequest(requestId, grant = false)
            return
        }
        val missing = WebMediaPermissionPolicy.androidPermissionNames(pending.resources).filter {
            activity.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        // 应用已有运行时权限仍需本次网站确认，不能绕过前面的 consent 阶段。
        if (missing.isEmpty()) {
            finishPendingRequest(requestId, grant = true)
            return
        }
        // 旧系统弹框尚未返回时拒绝本次网页申请，而不是覆盖系统槽位。
        if (!session.beginRuntime(requestId)) {
            finishPendingRequest(requestId, grant = false)
            return
        }
        runCatching { launchRuntimePermissions(missing.toTypedArray()) }
            .onFailure {
                // launch 同步失败没有未来结果，只有这种分支可以立即释放槽位。
                session.runtimeLaunchFailed(requestId)
                finishPendingRequest(requestId, grant = false)
            }
    }

    /**
     * 最终授权前再次验证页面身份，并只把已识别资源传给 PermissionRequest.grant。
     * grant 抛错时仍执行 deny，确保 WebView 不会永久等待宿主响应。
     */
    private fun finishPendingRequest(requestId: Long, grant: Boolean) {
        val pending = pendingRequest?.takeIf { it.id == requestId } ?: return
        // 网站确认不是应用级 CAMERA 权限的一部分，最后授权时必须单独核对。
        val siteConfirmed = session.canGrant(requestId)
        session.finish(requestId)
        pendingRequest = null
        confirmationDialog?.dismiss()
        confirmationDialog = null

        // 系统结果在 STARTED 交付也有效；真正停止后 pending 已被主动撤销。
        val canGrant = grant && siteConfirmed &&
            activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
            isRequestContextValid(pending.tabId, pending.webView, pending.pageUrl)
        val granted = if (canGrant) {
            runCatching {
                pending.request.grant(WebMediaPermissionPolicy.webViewResourceNames(pending.resources))
            }.isSuccess
        } else {
            false
        }
        if (granted) {
            approvedResourcesByTab.getOrPut(pending.tabId, ::linkedSetOf).addAll(pending.resources)
        } else {
            deny(pending.request)
        }
        publish(pending.tabId)
    }

    private fun clearTab(tabId: String) {
        if (pendingRequest?.tabId == tabId) cancelPendingRequest()
        approvedResourcesByTab.remove(tabId)
        publish(tabId)
    }

    /** WebView 主动取消时只收口 UI；应用取消时还必须明确调用 deny。 */
    private fun cancelPendingRequest(respondToWebView: Boolean = true) {
        val pending = pendingRequest ?: return
        // 导航取消只撤销网页许可；原系统请求继续持有结果归属直到返回。
        session.finish(pending.id)
        pendingRequest = null
        confirmationDialog?.dismiss()
        confirmationDialog = null
        if (respondToWebView) deny(pending.request)
        publish(pending.tabId)
    }

    private fun publish(tabId: String, emphasized: Set<WebMediaResource> = emptySet()) {
        onIndicatorStateChanged(tabId, resourcesFor(tabId), emphasized)
    }

    private fun deny(request: PermissionRequest) {
        runCatching(request::deny)
    }

    private data class PendingRequest(
        val id: Long,
        val tabId: String,
        val webView: WebView,
        val pageUrl: String?,
        val request: PermissionRequest,
        val resources: LinkedHashSet<WebMediaResource>,
    )
}
