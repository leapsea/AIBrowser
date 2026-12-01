package com.leapsea.aibrowser.ui.browser

import android.view.ActionMode
import android.view.MenuItem
import android.widget.Toast
import androidx.activity.ComponentActivity
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.domain.search.BrowserSearchCoordinator
import com.leapsea.aibrowser.ui.tabs.BrowserTabSession
import com.leapsea.aibrowser.ui.tabs.TabSessionManager
import org.json.JSONArray

/**
 * 网页文字选择栏中浏览器级动作的唯一所有者：在系统 ActionMode 菜单中追加“搜索”和“翻译”，
 * 点击后从当前 WebView 异步读取选区纯文本，再交给默认搜索或选区翻译。
 *
 * 从 BrowserActivity 拆出后，Activity 只在 onActionModeStarted 中转发系统回调；
 * 选区文本不保存在任何字段中，只作为本次动作的参数短期持有。
 *
 * @param sessionManager 返回已装配的 TabSessionManager；数据恢复等待页返回 null，此时不追加菜单。
 * @param searchCoordinator 浏览页的搜索会话，负责按默认搜索引擎生成受控的搜索 URL。
 * @param translateSelectedText 选区翻译入口，由网页翻译控制器执行语种识别与模型检查。
 */
internal class WebSelectionActionsController(
    private val activity: ComponentActivity,
    private val sessionManager: () -> TabSessionManager?,
    private val searchCoordinator: BrowserSearchCoordinator,
    private val translateSelectedText: (BrowserTabSession, String) -> Unit,
) {
    // 菜单回调均在追加菜单之后触发，此时 TabSessionManager 必然已装配。
    private val tabManager: TabSessionManager get() = requireNotNull(sessionManager())

    /**
     * WebView 的系统文字选择栏仍负责复制等基础能力；这里只追加浏览器级搜索和翻译。
     * 菜单点击后再次从当前 WebView 读取选区，避免把站点文本长期保存在 Activity 状态中。
     * ActionMode 也可能来自地址栏等普通输入控件，因此必须确认当前 WebView 持有焦点。
     * 自定义 ID 固定在应用命名空间内，重入回调时先查重，避免同一菜单重复追加项目。
     * 选区读取是异步操作，ActionMode 必须等待 JS 回调后再结束，否则 Chromium 会先清空选区。
     * 搜索和翻译只消费纯文本，不允许选区内容影响 Intent action、组件名或本地文件路径。
     * 系统复制、全选与网页自带菜单保持原行为，浏览器不接管它们的顺序和可见性。
     * 窄屏由系统决定是否折叠进溢出菜单，应用不假定两个动作始终同时显示在顶栏。
     */
    fun onActionModeStarted(mode: ActionMode) {
        if (sessionManager()?.activeTab()?.webView?.hasFocus() != true) return
        if (mode.menu.findItem(SELECTION_ACTION_SEARCH) == null) {
            mode.menu.add(0, SELECTION_ACTION_SEARCH, SELECTION_ACTION_ORDER, R.string.web_selection_search)
                .apply {
                    setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                    setOnMenuItemClickListener {
                        // 先读取选区再关闭 ActionMode；提前 finish 会让异步 JS 读到空字符串。
                        captureSelectedText { tab, text ->
                            mode.finish()
                            searchSelectedText(tab, text)
                        }
                        true
                    }
                }
        }
        if (mode.menu.findItem(SELECTION_ACTION_TRANSLATE) == null) {
            mode.menu.add(
                0,
                SELECTION_ACTION_TRANSLATE,
                SELECTION_ACTION_ORDER + 1,
                R.string.web_selection_translate,
            ).apply {
                setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                setOnMenuItemClickListener {
                    captureSelectedText { tab, text ->
                        mode.finish()
                        translateSelectedText(tab, text)
                    }
                    true
                }
            }
        }
    }

    /**
     * evaluateJavascript 返回 JSON 字符串字面量，必须通过 JSON 解析而不能手动去引号。
     * 选区限制为四千字符，避免超长 DOM 选择造成 Binder 回调和离线翻译任务膨胀。
     * 回调再次核对 WebView 实例，Tab 已关闭或跨分组重建时不会把旧选区交给新页面。
     * 空选区保留 ActionMode，用户仍可重新选择；只有得到有效文本后才执行目标动作。
     * 文本不写入 SavedState、数据库或诊断日志，回调结束后仅由后续动作短期持有。
     */
    private fun captureSelectedText(action: (BrowserTabSession, String) -> Unit) {
        val tab = tabManager.activeTab() ?: return
        tab.webView.evaluateJavascript(SELECTION_TEXT_SCRIPT) { raw ->
            val selected = runCatching { JSONArray("[$raw]").optString(0) }
                .getOrDefault("")
                .trim()
                .take(MAX_SELECTED_TEXT_LENGTH)
            if (selected.isBlank()) {
                toast(getString(R.string.web_selection_empty))
                return@evaluateJavascript
            }
            if (tabManager.findTab(tab.id)?.webViewOrNull === tab.webView) action(tab, selected)
        }
    }

    /**
     * 选择搜索在原页面所属分组新建 Tab，保留当前阅读上下文和分组 Profile。
     * 搜索引擎使用用户当前默认项，不复用另一个 Tab 的临时搜索页上下文。
     * URL 仍由 SearchPageResolver 编码，选中文字不能直接拼接到模板或绕过占位符规则。
     * 新 Tab 由 TabSessionManager 统一执行上限、持久化和焦点切换，不直接创建 WebView。
     * 仓储为空或读取失败时只提示，不使用硬编码备用搜索站点改变用户选择。
     */
    private fun searchSelectedText(sourceTab: BrowserTabSession, selectedText: String) {
        val targetUrl = searchCoordinator.targetForDefaultSearch(selectedText)
        if (targetUrl == null) {
            toast(getString(R.string.browser_search_engine_unavailable))
            return
        }
        runCatching { tabManager.createTabInGroup(sourceTab.groupId, targetUrl) }
            .onFailure { toast(getString(R.string.tab_limit_reached, MAX_TABS)) }
    }

    /** 选区动作反馈统一使用短 Toast，与浏览页其他入口保持一致。 */
    private fun toast(message: String) {
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
    }

    /** 文案统一按宿主 Activity 的语言配置解析，保证与浏览页其他文本一致。 */
    private fun getString(resId: Int, vararg formatArgs: Any): String = activity.getString(resId, *formatArgs)

    private companion object {
        // 与 TabSessionManager 同源，提示文案中的数字不会与实际上限不一致。
        const val MAX_TABS = TabSessionManager.DEFAULT_MAX_TABS
        // 选区上限与脚本内的 slice 保持一致；菜单 ID 固定在应用命名空间，避免与网页或系统菜单冲突。
        const val MAX_SELECTED_TEXT_LENGTH = 4_000
        const val SELECTION_ACTION_SEARCH = 0x41_49_01
        const val SELECTION_ACTION_TRANSLATE = 0x41_49_02
        const val SELECTION_ACTION_ORDER = 80
        const val SELECTION_TEXT_SCRIPT =
            "(function(){return String(window.getSelection?window.getSelection():'').slice(0,4000);})()"
    }
}
