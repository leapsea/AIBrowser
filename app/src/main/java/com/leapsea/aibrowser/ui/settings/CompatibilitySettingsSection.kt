package com.leapsea.aibrowser.ui.settings

import android.app.Activity
import android.webkit.WebSettings
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import com.leapsea.aibrowser.AppGraph
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.domain.useragent.UserAgentPolicy

/**
 * “兼容性与网络”分区绑定器：移动/桌面 User-Agent 覆盖。
 *
 * 从浏览分区拆出，使每个设置分类页只绑定自己布局里的控件。所有偏好都是应用级设置，
 * 浏览页回到前台时自行读取并应用到存活 Tab，这里不持有 BrowserActivity 或 WebView。
 */
internal class CompatibilitySettingsSection(
    private val activity: Activity,
    private val graph: AppGraph,
) {
    private lateinit var userAgentSystemValue: TextView
    private lateinit var userAgentMobileOverride: EditText
    private lateinit var userAgentDesktopOverride: EditText
    private lateinit var userAgentDesktopEffective: TextView
    private lateinit var userAgentStatus: TextView

    fun bind() {
        userAgentSystemValue = activity.findViewById(R.id.user_agent_system_value)
        userAgentMobileOverride = activity.findViewById(R.id.user_agent_mobile_override)
        userAgentDesktopOverride = activity.findViewById(R.id.user_agent_desktop_override)
        userAgentDesktopEffective = activity.findViewById(R.id.user_agent_desktop_effective)
        userAgentStatus = activity.findViewById(R.id.user_agent_status)
        // UA 两个输入框共用一个保存按钮，避免逐字符落盘产生半成品覆盖值。
        activity.findViewById<Button>(R.id.user_agent_save_button).setOnClickListener { saveUserAgent() }
    }

    /** [restoreDrafts] 为 true 时保留输入框中尚未保存的草稿（配置重建后首次显示）。 */
    fun render(restoreDrafts: Boolean) {
        if (!restoreDrafts) renderUserAgentSettings()
    }

    /**
     * 展示系统默认 UA、两种覆盖值与桌面模式下最终生效的 UA，
     * 生效值与浏览页共用 UserAgentPolicy 计算，避免设置页预览与实际请求不一致。
     */
    private fun renderUserAgentSettings() {
        val systemDefault = WebSettings.getDefaultUserAgent(activity)
        val settings = graph.userAgentSettingsRepository.load()
        userAgentSystemValue.text = activity.getString(R.string.user_agent_system_format, systemDefault)
        userAgentMobileOverride.setText(settings.mobileOverride.orEmpty())
        userAgentDesktopOverride.setText(settings.desktopOverride.orEmpty())
        userAgentDesktopEffective.text = activity.getString(
            R.string.user_agent_desktop_effective_format,
            UserAgentPolicy.resolve(systemDefault, settings, desktopMode = true),
        )
    }

    /** 输入先经 UserAgentPolicy 规范化与校验，非法输入不落盘；保存成功后重新投影生效值。 */
    private fun saveUserAgent() {
        val settings = runCatching {
            UserAgentPolicy.settings(
                mobileInput = userAgentMobileOverride.text.toString(),
                desktopInput = userAgentDesktopOverride.text.toString(),
            )
        }.getOrElse {
            userAgentStatus.setText(R.string.user_agent_save_failed)
            return
        }
        runCatching { graph.userAgentSettingsRepository.save(settings) }
            .onSuccess {
                userAgentStatus.setText(R.string.user_agent_saved)
                renderUserAgentSettings()
            }
            .onFailure {
                userAgentStatus.setText(R.string.user_agent_save_failed)
            }
    }
}
