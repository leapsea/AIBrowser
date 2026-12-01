package com.leapsea.aibrowser.ui.settings

import android.app.Activity
import android.widget.Button
import android.widget.RadioGroup
import android.widget.TextView
import com.leapsea.aibrowser.AppGraph
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.domain.tabs.TabWebViewPoolPolicy
import com.leapsea.aibrowser.domain.tabs.TabWebViewPoolSettings

/**
 * “标签与会话”分区绑定器：恢复跨分组移动提示、实时页面数量。
 *
 * 只写入应用级偏好，不持有 BrowserActivity 或 TabSessionManager；浏览器回到前台时读取新值。
 */
internal class TabsSettingsSection(
    private val activity: Activity,
    private val graph: AppGraph,
) {
    private lateinit var tabGroupSettingsStatus: TextView
    private lateinit var webViewPoolSizeGroup: RadioGroup
    private lateinit var webViewPoolSizeStatus: TextView
    // 程序性回显期间置位，阻止监听器把投影误当作用户选择而重复保存。
    private var bindingWebViewPoolSize = false

    fun bind() {
        tabGroupSettingsStatus = activity.findViewById(R.id.tab_group_settings_status)
        webViewPoolSizeGroup = activity.findViewById(R.id.webview_pool_size_group)
        webViewPoolSizeStatus = activity.findViewById(R.id.webview_pool_size_status)
        activity.findViewById<Button>(R.id.restore_tab_move_warning_button).setOnClickListener {
            runCatching { graph.tabMoveWarningSettingsRepository.restoreWarnings() }
                .onSuccess { tabGroupSettingsStatus.setText(R.string.tab_group_move_warning_restored) }
        }
        webViewPoolSizeGroup.setOnCheckedChangeListener { _, checkedId ->
            if (bindingWebViewPoolSize) return@setOnCheckedChangeListener
            val size = when (checkedId) {
                R.id.webview_pool_size_3 -> TabWebViewPoolPolicy.MIN_SIZE
                R.id.webview_pool_size_4 -> TabWebViewPoolPolicy.BALANCED_SIZE
                R.id.webview_pool_size_5 -> TabWebViewPoolPolicy.MAX_SIZE
                else -> return@setOnCheckedChangeListener
            }
            saveWebViewPoolSize(size)
        }
    }

    /** 程序性回显不得重入保存，配额变化由 BrowserActivity 返回前台后应用。 */
    fun render() {
        val size = graph.tabWebViewPoolSettingsRepository.load().maxLiveWebViews
        val checkedId = when (size) {
            TabWebViewPoolPolicy.BALANCED_SIZE -> R.id.webview_pool_size_4
            TabWebViewPoolPolicy.MAX_SIZE -> R.id.webview_pool_size_5
            else -> R.id.webview_pool_size_3
        }
        bindingWebViewPoolSize = true
        webViewPoolSizeGroup.check(checkedId)
        bindingWebViewPoolSize = false
    }

    /** 任何落盘失败都会重新投影上次有效选项。 */
    private fun saveWebViewPoolSize(size: Int) {
        runCatching {
            graph.tabWebViewPoolSettingsRepository.save(
                TabWebViewPoolSettings(TabWebViewPoolPolicy.requireSelectable(size)),
            )
        }.onSuccess {
            webViewPoolSizeStatus.setText(R.string.webview_pool_size_saved)
            render()
        }.onFailure {
            webViewPoolSizeStatus.setText(R.string.webview_pool_size_save_failed)
            render()
        }
    }
}
