package com.leapsea.aibrowser.ui.browser

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.ui.tabs.BrowserTabSession

/**
 * Tab 行只绑定显示状态；选择、关闭、拖动监听由宿主在创建行时安装一次。
 * 标题、图标和自动化徽标变化不会替换行实例，保持滚动位置与无障碍焦点。
 */
class TabListRowBinder(
    private val context: Context,
    private val primaryColor: () -> Int,
    private val rowBackground: (Boolean) -> Drawable,
    private val location: (BrowserTabSession) -> String,
    private val bindIcon: (ImageView, BrowserTabSession) -> Unit,
) {
    fun bind(item: View, tab: BrowserTabSession, selected: Boolean, automationActive: Boolean) {
        val title = item.findViewById<TextView>(R.id.tab_item_title)
        // 标题长度只影响显示，WebView 与持久化标题保持完整。
        val displayTitle = tab.title.ifBlank { context.getString(R.string.tab_default_title) }.take(32)
        title.text = displayTitle
        title.setTextColor(if (selected) primaryColor() else context.getColor(R.color.text_primary))
        title.setTypeface(title.typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
        item.findViewById<TextView>(R.id.tab_item_url).text = location(tab)
        // 未选中使用 INVISIBLE 保留布局占位，避免不同状态改变行宽。
        item.findViewById<View>(R.id.tab_item_active_indicator).visibility = if (selected) View.VISIBLE else View.INVISIBLE
        // 选中背景由现有主题工厂提供，绑定器不定义第二套视觉样式。
        item.background = rowBackground(selected)
        item.clipToOutline = true
        // 图标沿用浏览器现有缓存入口，不为列表绑定再次发起网络抓取。
        bindIcon(item.findViewById(R.id.tab_item_icon), tab)
        val tabDescription = if (selected) context.getString(R.string.tab_current_description, displayTitle) else displayTitle
        val automationBadge = item.findViewById<ImageView>(R.id.tab_item_automation_badge)
        automationBadge.visibility = if (automationActive) View.VISIBLE else View.GONE
        // 视觉状态与朗读文案在同一次绑定中更新，复用行不能残留旧任务状态。
        item.contentDescription = if (automationActive) {
            context.getString(R.string.tab_automation_active_description, tabDescription)
        } else tabDescription
        // 关闭按钮复用行的当前标题，防止辅助功能仍读出上一个页面名称。
        item.findViewById<ImageButton>(R.id.tab_item_close).contentDescription =
            context.getString(R.string.tab_close_description, displayTitle)
    }
}
