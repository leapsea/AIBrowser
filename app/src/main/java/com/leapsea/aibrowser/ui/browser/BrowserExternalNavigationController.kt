package com.leapsea.aibrowser.ui.browser

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.domain.navigation.ExternalNavigationPrompt
import com.leapsea.aibrowser.domain.navigation.ExternalNavigationRequest
import com.leapsea.aibrowser.domain.navigation.LatestExternalNavigationCoordinator

/**
 * 管理非 HTTP(S) 外跳的平台解析、最新请求和确认对话框生命周期。
 *
 * 控制器与 Activity 同生命周期，不进入 AppGraph；调用方必须在 onPause/onDestroy
 * 清理它。页面可见性仍由 BrowserActivity 基于 Tab 和 WebView 实例实时确认。
 */
class BrowserExternalNavigationController(
    private val activity: Activity,
    private val isSourceVisible: (String) -> Boolean,
    private val showMessage: (Int) -> Unit,
    private val coordinator: LatestExternalNavigationCoordinator = LatestExternalNavigationCoordinator(),
) {
    private var dialog: AlertDialog? = null
    private var dialogToken: Long? = null

    /** 不信任的页面 URL 先经白名单规则收缩为隐式 Intent，再显示确认。 */
    fun request(sourceTabId: String, rawUrl: String) {
        val safeNavigation = ExternalNavigationIntentPolicy.parse(rawUrl)
        if (safeNavigation == null) {
            showMessage(R.string.external_navigation_invalid)
            return
        }
        val resolveInfo = activity.packageManager.resolveActivity(
            safeNavigation.intent,
            PackageManager.MATCH_DEFAULT_ONLY,
        )
        val activityInfo = resolveInfo?.activityInfo
        val handlerLabel = resolveInfo
            ?.loadLabel(activity.packageManager)
            ?.toString()
            ?.takeIf(String::isNotBlank)
            ?: activity.getString(R.string.external_navigation_handler_unknown)
        val handlerKey = activityInfo?.let { "${it.packageName}/${it.name}" }
            ?: activity.getString(R.string.external_navigation_handler_unknown)
        val prompt = coordinator.submit(
            ExternalNavigationRequest(
                sourceTabId = sourceTabId,
                scheme = safeNavigation.scheme,
                destination = safeNavigation.destination,
                handlerKey = handlerKey,
                handlerLabel = handlerLabel,
            ),
        )
        // 新请求已成为 latest 后再关旧对话框，旧 token 的 dismiss 不会取消新请求。
        dismissDialog()
        showPrompt(prompt, safeNavigation.intent)
    }

    /** 切换 Tab 后只保留来自新活动页的确认，防止旧页窃取用户点击。 */
    fun onActiveTabChanged(activeTabId: String) {
        val prompt = coordinator.current()?.takeIf { it.request.sourceTabId != activeTabId } ?: return
        coordinator.cancel(prompt.token)
        if (dialogToken == prompt.token) dismissDialog()
    }

    /** Tab 关闭、WebView 回收或页面开始导航都会撤销它发起的确认。 */
    fun cancelForTab(tabId: String) {
        val prompt = coordinator.current()
        if (!coordinator.cancelForTab(tabId)) return
        if (prompt != null && dialogToken == prompt.token) dismissDialog()
    }

    /** Activity 失去可见性后不允许保留任何网页外跳授权。 */
    fun clear() {
        coordinator.clear()
        dismissDialog()
    }

    private fun showPrompt(prompt: ExternalNavigationPrompt, target: Intent) {
        if (!isSourceVisible(prompt.request.sourceTabId)) {
            coordinator.cancel(prompt.token)
            return
        }
        val nextDialog = AlertDialog.Builder(activity)
            .setTitle(R.string.external_navigation_confirm_title)
            .setMessage(
                activity.getString(
                    R.string.external_navigation_confirm_message,
                    prompt.request.scheme,
                    prompt.request.destination,
                    prompt.request.handlerLabel,
                ),
            )
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.external_navigation_confirm_open) { _, _ ->
                val confirmed = coordinator.confirm(prompt.token) ?: return@setPositiveButton
                if (!isSourceVisible(confirmed.sourceTabId)) return@setPositiveButton
                try {
                    activity.startActivity(
                        Intent.createChooser(
                            target,
                            activity.getString(R.string.external_navigation_chooser_title),
                        ),
                    )
                } catch (_: ActivityNotFoundException) {
                    showMessage(R.string.external_navigation_unavailable)
                }
            }
            .create()
        nextDialog.setOnDismissListener {
            coordinator.cancel(prompt.token)
            if (dialogToken == prompt.token) {
                dialog = null
                dialogToken = null
            }
        }
        dialog = nextDialog
        dialogToken = prompt.token
        nextDialog.show()
    }

    private fun dismissDialog() {
        dialog?.dismiss()
        dialog = null
        dialogToken = null
    }
}
