package com.leapsea.aibrowser.ui.settings

import android.content.Intent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.leapsea.aibrowser.AppGraph
import com.leapsea.aibrowser.domain.download.DownloadThreadPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.domain.bookmarks.HomePageDestination
import com.leapsea.aibrowser.domain.bookmarks.HomePagePolicy
import com.leapsea.aibrowser.domain.plugin.PluginCapability
import com.leapsea.aibrowser.domain.search.SearchResultLinkSettings
import com.leapsea.aibrowser.domain.webdisplay.TextZoomPolicy
import com.leapsea.aibrowser.domain.webdisplay.WebDisplaySettings
import com.leapsea.aibrowser.ui.adblock.AdBlockSubscriptionActivity
import com.leapsea.aibrowser.ui.networkrequests.NetworkFilterRuleManagementActivity
import com.leapsea.aibrowser.ui.search.SearchEngineManagementActivity

/**
 * 设置页“浏览”相关偏好的绑定器：主页、网页字号、搜索引擎管理与搜索结果直达、
 * 广告过滤开关与订阅/规则入口，以及单任务下载连接数。User-Agent 已拆到 [CompatibilitySettingsSection]。
 *
 * 从 SettingsActivity 拆出，只持有这些控件与其绑定标志；Activity 负责在 onCreate 调用 [bind]、
 * onResume 调用 [render]。所有偏好都是应用级设置，浏览页回到前台时自行读取并应用到存活 Tab，
 * 这里不持有 BrowserActivity、TabSessionManager 或 WebView 实例。
 */
internal class BrowsingSettingsSection(
    private val activity: ComponentActivity,
    private val graph: AppGraph,
) {
    private lateinit var homeMode: RadioGroup
    private lateinit var homeBookmarks: RadioButton
    private lateinit var homeCustom: RadioButton
    private lateinit var homeCustomUrl: EditText
    private lateinit var homeStatus: TextView
    private lateinit var webTextZoomSeekBar: SeekBar
    private lateinit var webTextZoomValue: TextView
    private lateinit var webTextZoomStatus: TextView
    private lateinit var downloadConnections: EditText
    private lateinit var downloadStatus: TextView
    private lateinit var searchResultDirectLinksSwitch: Switch
    private lateinit var searchResultDirectLinksError: TextView
    private lateinit var adBlockEnabledSwitch: Switch
    private lateinit var adBlockStatus: TextView
    // 程序化回显期间置位，阻止监听器把投影误当作用户操作而重复保存。
    private var bindingAdBlockSwitch = false
    private var bindingSearchResultDirectLinksSwitch = false
    private var bindingWebTextZoom = false

    /** 查找本分区 View 并注册交互；布局缺失时会在打开设置页时立即暴露。 */
    fun bind() {
        homeMode = activity.findViewById(R.id.home_page_mode)
        homeBookmarks = activity.findViewById(R.id.home_page_bookmarks)
        homeCustom = activity.findViewById(R.id.home_page_custom)
        homeCustomUrl = activity.findViewById(R.id.home_page_custom_url)
        homeStatus = activity.findViewById(R.id.home_page_status)
        webTextZoomSeekBar = activity.findViewById(R.id.web_text_zoom_seek_bar)
        webTextZoomValue = activity.findViewById(R.id.web_text_zoom_value)
        webTextZoomStatus = activity.findViewById(R.id.web_text_zoom_status)
        downloadConnections = activity.findViewById(R.id.download_parallel_connections)
        downloadStatus = activity.findViewById(R.id.download_settings_status)
        searchResultDirectLinksSwitch = activity.findViewById(R.id.search_result_direct_links_switch)
        searchResultDirectLinksError = activity.findViewById(R.id.search_result_direct_links_error)
        adBlockEnabledSwitch = activity.findViewById(R.id.ad_block_enabled_switch)
        adBlockStatus = activity.findViewById(R.id.ad_block_settings_status)
        // 订阅源与自定义规则各自是可滚动的独立页面，不嵌套在设置 ScrollView 内。
        activity.findViewById<View>(R.id.ad_block_subscriptions_button).setOnClickListener {
            activity.startActivity(Intent(activity, AdBlockSubscriptionActivity::class.java))
        }
        activity.findViewById<View>(R.id.ad_block_rules_button).setOnClickListener {
            activity.startActivity(Intent(activity, NetworkFilterRuleManagementActivity::class.java))
        }
        // 连接数需显式保存，输入过程中的空值或越界值不会落盘。
        activity.findViewById<Button>(R.id.download_settings_save_button).setOnClickListener { saveDownloadSettings() }
        // 两个 Switch 的程序化回显由各自的绑定标志屏蔽，只有用户操作才会写入偏好。
        adBlockEnabledSwitch.setOnCheckedChangeListener { _, enabled ->
            if (!bindingAdBlockSwitch) setNetworkFilterPluginsEnabled(enabled)
        }
        searchResultDirectLinksSwitch.setOnCheckedChangeListener { _, enabled ->
            if (!bindingSearchResultDirectLinksSwitch) saveSearchResultDirectLinksSetting(enabled)
        }
        // 主页需要显式保存：自定义地址可能处于编辑中途，不能随单选切换立即落盘。
        activity.findViewById<Button>(R.id.home_page_save_button).setOnClickListener { saveHomePage() }
        activity.findViewById<Button>(R.id.search_engine_management_button).setOnClickListener {
            activity.startActivity(Intent(activity, SearchEngineManagementActivity::class.java))
        }
        // 只有选择“自定义地址”时输入框才可编辑，与保存时的分支判断保持一致。
        homeMode.setOnCheckedChangeListener { _, checkedId ->
            homeCustomUrl.isEnabled = checkedId == R.id.home_page_custom
        }
        // 滑条刻度由 TextZoomPolicy 统一换算为百分比，设置页不复制字号档位常量。
        webTextZoomSeekBar.max = TextZoomPolicy.MAX_PROGRESS
        // 拖动时只预览数值，停止后再落盘，避免每个像素都产生一次 SharedPreferences 写入。
        webTextZoomSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                webTextZoomValue.text = getString(
                    R.string.web_text_zoom_value,
                    TextZoomPolicy.fromProgress(progress),
                )
                if (fromUser) webTextZoomStatus.text = ""
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                if (!bindingWebTextZoom) saveWebTextZoom(TextZoomPolicy.fromProgress(webTextZoomSeekBar.progress))
            }
        })
        // 重置直接保存默认字号，滑条与数值随后由保存成功的投影刷新。
        activity.findViewById<Button>(R.id.web_text_zoom_reset_button).setOnClickListener {
            saveWebTextZoom(TextZoomPolicy.DEFAULT_PERCENT)
        }
    }

    /**
     * 从仓储重新投影本分区；[restoreDrafts] 为 true 表示语言切换重建后首次显示，
     * 此时保留主页与下载连接数输入框中尚未保存的草稿，不用已落盘值覆盖。
     */
    fun render(restoreDrafts: Boolean) {
        if (!restoreDrafts) {
            renderHomePageSetting()
            renderDownloadSettings()
        }
        // 以下控件没有可编辑草稿，任何时候都直接投影已落盘值。
        renderWebTextZoomSetting()
        renderAdBlockSettings()
        renderSearchResultDirectLinksSetting()
    }

    /** 广告过滤开关作用于全部具备网络过滤能力的插件，集合来自插件注册表而非硬编码 ID。 */
    private fun networkFilterPluginIds(): Set<String> = graph.pluginRegistry
        .withCapability(PluginCapability.NETWORK_FILTER)
        .mapTo(linkedSetOf()) { it.manifest.id }

    /**
     * 只有全部网络过滤插件都已启用时才显示为开启；没有可用插件时禁用开关并说明原因。
     */
    private fun renderAdBlockSettings() {
        val pluginIds = networkFilterPluginIds()
        val enabledIds = graph.pluginEnablementRepository.enabledPluginIds()
        bindingAdBlockSwitch = true
        adBlockEnabledSwitch.isEnabled = pluginIds.isNotEmpty()
        adBlockEnabledSwitch.isChecked = pluginIds.isNotEmpty() && pluginIds.all(enabledIds::contains)
        bindingAdBlockSwitch = false
        adBlockStatus.setText(
            when {
                pluginIds.isEmpty() -> R.string.ad_block_settings_unavailable
                adBlockEnabledSwitch.isChecked -> R.string.ad_block_settings_enabled
                else -> R.string.ad_block_settings_disabled
            }
        )
    }

    /** 一次性启用或停用全部网络过滤插件；浏览页回到前台时重新编译过滤快照。 */
    private fun setNetworkFilterPluginsEnabled(enabled: Boolean) {
        val pluginIds = networkFilterPluginIds()
        pluginIds.forEach { graph.pluginEnablementRepository.setEnabled(it, enabled) }
        adBlockStatus.setText(
            if (enabled && pluginIds.isNotEmpty()) R.string.ad_block_settings_enabled
            else R.string.ad_block_settings_disabled
        )
    }

    /** 浏览器回到前台时读取新值并更新各 Tab 的注入脚本。 */
    private fun renderSearchResultDirectLinksSetting(
        settings: SearchResultLinkSettings = graph.searchResultLinkSettingsRepository.load(),
    ) {
        bindingSearchResultDirectLinksSwitch = true
        searchResultDirectLinksSwitch.isChecked = settings.directLinks
        bindingSearchResultDirectLinksSwitch = false
    }

    /** commit 失败后将控件恢复为真实落盘值，而不是用户刚刚点击的值。 */
    private fun saveSearchResultDirectLinksSetting(enabled: Boolean) {
        runCatching {
            graph.searchResultLinkSettingsRepository.save(SearchResultLinkSettings(directLinks = enabled))
        }.onSuccess {
            searchResultDirectLinksError.visibility = View.GONE
            renderSearchResultDirectLinksSetting()
        }.onFailure {
            val restored = runCatching { graph.searchResultLinkSettingsRepository.load() }
                .getOrDefault(SearchResultLinkSettings(directLinks = !enabled))
            renderSearchResultDirectLinksSetting(restored)
            searchResultDirectLinksError.visibility = View.VISIBLE
        }
    }

    /** 主页为收藏页时禁用自定义地址输入框，为自定义地址时回显已保存的规范化 URL。 */
    private fun renderHomePageSetting() {
        when (val destination = graph.homePageSettingsRepository.load()) {
            HomePageDestination.Bookmarks -> {
                homeBookmarks.isChecked = true
                homeCustomUrl.isEnabled = false
            }
            is HomePageDestination.CustomUrl -> {
                homeCustom.isChecked = true
                homeCustomUrl.isEnabled = true
                homeCustomUrl.setText(destination.url)
            }
        }
    }

    /** 滑条回显只投影已持久化值，程序设置 progress 不触发二次保存。 */
    private fun renderWebTextZoomSetting() {
        val percent = graph.webDisplaySettingsRepository.load().textZoomPercent
        bindingWebTextZoom = true
        webTextZoomSeekBar.progress = TextZoomPolicy.toProgress(percent)
        webTextZoomValue.text = getString(R.string.web_text_zoom_value, percent)
        bindingWebTextZoom = false
    }

    /** 用户停止拖动或点击重置后立即持久化，不要求额外的总保存按钮。 */
    private fun saveWebTextZoom(percent: Int) {
        runCatching {
            graph.webDisplaySettingsRepository.save(WebDisplaySettings(TextZoomPolicy.requireSelectable(percent)))
        }.onSuccess {
            renderWebTextZoomSetting()
            webTextZoomStatus.setText(R.string.web_text_zoom_saved)
        }.onFailure {
            renderWebTextZoomSetting()
            webTextZoomStatus.setText(R.string.web_text_zoom_save_failed)
        }
    }

    /**
     * 自定义地址经 HomePagePolicy 规范化后保存，并把规范化结果回写输入框；
     * 非法地址只提示失败，不改变已保存的主页。
     */
    private fun saveHomePage() {
        val destination = runCatching {
            if (homeBookmarks.isChecked) {
                HomePageDestination.Bookmarks
            } else {
                HomePagePolicy.customUrl(homeCustomUrl.text.toString())
            }
        }.getOrElse {
            homeStatus.setText(R.string.home_page_save_failed)
            return
        }
        graph.homePageSettingsRepository.save(destination)
        if (destination is HomePageDestination.CustomUrl) homeCustomUrl.setText(destination.url)
        homeStatus.setText(R.string.home_page_saved)
    }

    /** 下载设置来自默认进程，页面重建后重新读取其已提交状态。 */
    private fun renderDownloadSettings() {
        // Provider IPC 在后台读取，保持设置页滚动和返回手势可响应。
        activity.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { graph.downloadSettingsRepository.load() } }
            // LifecycleScope 在页面销毁时撤销交付，后台结果不再访问旧 EditText。
            result.onSuccess { downloadConnections.setText(it.parallelConnections.toString()) }
                .onFailure { downloadStatus.setText(R.string.download_settings_unavailable) }
        }
    }

    private fun saveDownloadSettings() {
        val connections = downloadConnections.text.toString().toIntOrNull()
        if (connections == null || connections !in DownloadThreadPolicy.MIN_CONNECTIONS..DownloadThreadPolicy.MAX_CONNECTIONS) {
            downloadStatus.setText(R.string.download_settings_save_failed)
            return
        }
        // 点击时冻结输入值并串行提交，连续点击不会启动重叠写入。
        val save = activity.findViewById<Button>(R.id.download_settings_save_button)
        save.isEnabled = false
        activity.lifecycleScope.launch {
            // 只改连接数，其他全局字段从单一所有者重新读取，避免写回页面的旧缓存。
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    graph.downloadSettingsRepository.save(
                        graph.downloadSettingsRepository.load().copy(parallelConnections = connections),
                    )
                }
            }
            // 成功提示必须晚于 Provider 确认提交，失败文案区分输入格式与存储不可用。
            save.isEnabled = true
            downloadStatus.setText(if (result.isSuccess) R.string.download_settings_saved else R.string.download_settings_unavailable)
        }
    }

    /** 文案统一按宿主 Activity 的语言配置解析，保证与设置页其他文本一致。 */
    private fun getString(resId: Int, vararg formatArgs: Any): String = activity.getString(resId, *formatArgs)
}
