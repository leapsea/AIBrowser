package com.leapsea.aibrowser.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 小组件和 PiP 必须收紧垂直留白，但不能以压缩暂停触控槽或截断状态信息为代价。
 * 系统可能按设备策略重新计算窗口像素边界，因此只锁定应用可控制的资源 token 与比例。
 */
class CompactAutomationSurfaceLayoutTest {
    @Test
    fun `widget layouts use compact vertical tokens and preserve pause touch target`() {
        val compact = layout("widget_automation_compact.xml")
        val expanded = layout("widget_automation_expanded.xml")

        // 2x1 卡片仅减小上下内边距；横向信息密度与 48dp 暂停触控槽保持不变。
        assertTrue(compact.contains("android:paddingTop=\"4dp\""))
        assertTrue(compact.contains("android:paddingBottom=\"4dp\""))
        assertTrue(expanded.contains("android:paddingTop=\"8dp\""))
        assertTrue(expanded.contains("android:paddingBottom=\"8dp\""))
        assertTrue(compact.contains("android:id=\"@+id/widget_pause\""))
        assertTrue(compact.contains("android:layout_width=\"48dp\""))
        assertTrue(compact.contains("android:layout_height=\"48dp\""))
    }

    @Test
    fun `pip uses compact vertical padding and two to one aspect ratio`() {
        val layout = layout("activity_automation_mini_window.xml")
        val source = source("miniwindow/AutomationMiniWindowActivity.kt")

        // PiP 实际边界由系统决定，因此固定目标比例而非假定某一设备的像素尺寸。
        // 10dp 是为了保证大圆角屏幕下内容不被切断的精致安全间距。
        assertTrue(layout.contains("android:paddingTop=\"10dp\""))
        assertTrue(layout.contains("android:paddingBottom=\"10dp\""))
        assertTrue(source.contains("private const val PIP_ASPECT_WIDTH = 2"))
        assertTrue(source.contains("private const val PIP_ASPECT_HEIGHT = 1"))
        assertTextViewKeepsSingleLine(layout, "automation_mini_window_title")
        assertTextViewKeepsSingleLine(layout, "automation_mini_window_phase")
        assertTextViewKeepsSingleLine(layout, "automation_mini_window_detail")
    }

    @Test
    fun `pip running message is centered and uses a fixed digit slot`() {
        val layout = layout("activity_automation_mini_window.xml")
        val source = source("miniwindow/AutomationMiniWindowActivity.kt")
        val stableNumbers = source("miniwindow/StableNumericTextFactory.kt")
        val row = element(layout, "automation_mini_window_phase_row", "</LinearLayout>")
        val phase = element(layout, "automation_mini_window_phase")

        // 阶段与倒计时作为一个固定宽度文本整体居中，不得再用大号右侧空槽推偏文案。
        assertTrue(row.contains("android:gravity=\"center\""))
        assertTrue(phase.contains("android:layout_width=\"match_parent\""))
        assertTrue(phase.contains("android:fontFamily=\"monospace\""))
        assertTrue(phase.contains("android:gravity=\"center\""))
        assertTrue(phase.contains("android:textAlignment=\"center\""))
        assertTrue(!layout.contains("automation_mini_window_countdown\""))
        assertTrue(source.contains("StableNumericTextFactory.createCountdown"))
        assertTrue(source.contains("R.string.automation_mini_window_phase_running_countdown_display"))
        assertTrue(source.contains("phase.contentDescription = getString("))
        assertTrue(stableNumbers.contains("private class FixedWidthDigitSpan"))
        assertTrue(stableNumbers.contains(": ReplacementSpan()"))
        assertTrue(stableNumbers.contains("override fun getSize("))
        assertTrue(stableNumbers.contains("override fun draw("))
        assertTrue(stableNumbers.contains("('0'..'9').maxOf"))
        assertTrue(stableNumbers.contains("repeat(characterCount)"))
        assertTrue(stableNumbers.contains("(cellWidth - characterWidth) / 2f"))
    }

    @Test
    fun `pip runtime reuses fixed digit cells for minute and second groups`() {
        val source = source("miniwindow/AutomationMiniWindowActivity.kt")
        val stableNumbers = source("miniwindow/StableNumericTextFactory.kt")

        assertTrue(source.contains("runtime.text = StableNumericTextFactory.createClock("))
        assertTrue(source.contains("formattedClock = AutomationRuntimeFormatter.formatElapsedSeconds"))
        assertTrue(stableNumbers.contains("private val clockDigitGroup = Regex(\"\\\\d+\")"))
        assertTrue(stableNumbers.contains("CLOCK_GROUP_MINIMUM_SLOT_COUNT = 2"))
        assertTrue(stableNumbers.contains("clockDigitGroup.findAll(value)"))
    }

    @Test
    fun `pip removes logo and uses centered core tokens`() {
        val layout = layout("activity_automation_mini_window.xml")

        // 核心状态居中展示，通过 weight="1" 的 View 均匀分布上下空间。
        assertTrue(!layout.contains("<ImageView"))
        assertTrue(layout.contains("android:orientation=\"vertical\""))
        assertTrue(layout.contains("android:paddingStart=\"14dp\""))
        assertTrue(layout.contains("android:paddingEnd=\"14dp\""))
        // 任务标题退居辅助位置，核心阶段字号提升至 16sp。
        assertTextViewUsesTextSize(layout, "automation_mini_window_title", "14sp")
        assertTextViewUsesTextSize(layout, "automation_mini_window_phase", "16sp")
        assertTrue(layout.contains("android:gravity=\"center_horizontal\""))
    }

    @Test
    fun `pip auto counts use balanced left right distribution`() {
        val layout = layout("activity_automation_mini_window.xml")
        val container = element(layout, "automation_mini_window_auto_counts")
        
        // 完成与跳过分列左右，通过 weight="1" 的中置 View 撑开。
        assertTrue(container.contains("android:orientation=\"horizontal\""))
        val completed = element(layout, "automation_mini_window_completed_count")
        val skipped = element(layout, "automation_mini_window_skipped_count")
        assertTrue(completed.contains("android:layout_width=\"wrap_content\""))
        assertTrue(skipped.contains("android:layout_width=\"wrap_content\""))
        // 验证容器内存在中置弹性 View；使用 substring 确保跨过第一个子控件边界。
        val content = layout.substring(layout.indexOf("automation_mini_window_auto_counts"), layout.indexOf("automation_mini_window_other_tasks"))
        assertTrue(content.contains("<View") && content.contains("android:layout_weight=\"1\""))
    }

    @Test
    fun `pip switches bottom content by task kind without retaining counts`() {
        val source = source("miniwindow/AutomationMiniWindowActivity.kt")

        // 任务投影会在运行中切换主任务，状态消息优先于普通进度百分比展示。
        assertTrue(source.contains("detail.visibility = if (task.statusMessage != null) View.VISIBLE else View.GONE"))
        assertTrue(source.contains("autoCounts.visibility = if (isAutoBrowse) View.VISIBLE else View.GONE"))
        assertTrue(source.contains("completedCount.text = \"\""))
        assertTrue(source.contains("skippedCount.text = \"\""))
        assertTrue(source.contains("R.string.automation_mini_window_completed_count"))
        assertTrue(source.contains("R.string.automation_mini_window_skipped_count"))
    }

    // 逐个控件截取属性，避免其他 TextView 的 maxLines 意外掩盖状态行被改为换行的回归。
    private fun assertTextViewKeepsSingleLine(layout: String, id: String) {
        val start = layout.indexOf("android:id=\"@+id/$id\"")
        val end = layout.indexOf("/>", start)
        assertTrue(start >= 0 && end > start && layout.substring(start, end).contains("android:maxLines=\"1\""))
    }

    // 两个计数只可平分 auto_counts 的可用宽度，不能靠固定间距抵消长数字带来的溢出。
    private fun assertAutoBrowseCountsUseEqualRemainingWidth(layout: String) {
        val container = element(layout, "automation_mini_window_auto_counts")
        assertTrue(container.contains("android:layout_width=\"0dp\""))
        assertTrue(container.contains("android:layout_weight=\"1\""))
        listOf("automation_mini_window_completed_count", "automation_mini_window_skipped_count").forEach { id ->
            val count = element(layout, id)
            assertTrue(count.contains("android:layout_width=\"0dp\""))
            assertTrue(count.contains("android:layout_weight=\"1\""))
            assertTrue(count.contains("android:ellipsize=\"end\""))
            assertTrue(count.contains("android:gravity=\"start|center_vertical\""))
            assertTrue(count.contains("android:maxLines=\"1\""))
        }
    }

    /**
     * 运行时长必须复用阶段行，不能通过新增文本行抬高固定 2:1 PiP 的内容高度。
     * 刷新逻辑只在 Activity 本地 handler 中运行，任务 Publisher 不应出现每秒状态流。
     */
    private fun assertRuntimeSharesPhaseRowWithoutAddingHeight(layout: String, source: String) {
        val phase = element(layout, "automation_mini_window_phase")
        val runtime = element(layout, "automation_mini_window_runtime")
        assertTrue(phase.contains("android:layout_width=\"match_parent\""))
        assertTrue(phase.contains("android:gravity=\"center\""))
        assertTrue(runtime.contains("android:layout_width=\"0dp\""))
        assertTrue(runtime.contains("android:layout_weight=\"2\""))
        assertTrue(runtime.contains("android:visibility=\"gone\""))
        assertTrue(runtime.contains("android:gravity=\"end|center_vertical\""))
        assertTrue(source.contains("runtimeHandler.removeCallbacks(runtimeTicker)"))
        assertTrue(source.contains("runtime.contentDescription = \"\""))
        assertTrue(source.contains("R.string.automation_mini_window_phase_running_countdown"))
        assertTrue(source.contains("AutomationRuntimeFormatter.remainingSeconds"))
        assertTrue(source.contains("RUNTIME_TICK_INTERVAL_MS"))
    }

    // 紧凑规格依赖明确字号；只断言单行不足以防止后续以放大文本重新占用 PiP 高度。
    private fun assertTextViewUsesTextSize(layout: String, id: String, size: String) {
        assertTrue(element(layout, id).contains("android:textSize=\"$size\""))
    }

    /**
     * 资源测试没有实例化 Android View，按节点边界截取属性可避免其他控件的同名 token 造成假阳性。
     * 布局保持自闭合控件约定，若未来改为嵌套节点，该断言应随资源结构一起调整。
     */
    private fun element(layout: String, id: String, closingToken: String = "/>"): String {
        val start = layout.indexOf("android:id=\"@+id/$id\"")
        val end = layout.indexOf(closingToken, start)
        assertTrue(start >= 0 && end > start)
        return layout.substring(start, end)
    }

    // 支持从仓库根或 app 模块运行，避免执行目录掩盖资源契约失败。
    private fun layout(name: String): String = resource("res/layout/$name").readText()

    private fun source(path: String): String = resource("java/com/leapsea/aibrowser/ui/$path").readText()

    private fun resource(path: String): File =
        listOf(File("src/main/$path"), File("app/src/main/$path")).firstOrNull(File::isFile)
            ?: error("Missing resource: $path")
}
