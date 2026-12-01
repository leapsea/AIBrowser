package com.leapsea.aibrowser.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 锁定 Tab 拖动过程中“位置先预览、松手再排序”的视图合同。 */
class TabDragDropFeedbackContractTest {
    @Test
    fun `row halves select before and after insertion indicators`() {
        val source = browserSource()
        val rowTarget = source.substringAfter("private fun bindTabRowDropTarget")
            .substringBefore("private fun bindTabDropTarget")

        // LOCATION 仅投影落点；数据库顺序仍只在 DROP 时改变。
        assertTrue(rowTarget.contains("DragEvent.ACTION_DRAG_LOCATION"))
        assertTrue(rowTarget.contains("event.y < target.height / 2f"))
        assertTrue(rowTarget.contains("activateTabDropIndicator(if (useBefore) before else after)"))
        assertTrue(rowTarget.indexOf("DragEvent.ACTION_DROP") < rowTarget.indexOf("requestTabMove("))
    }

    @Test
    fun `indicator expands a colored gap and always clears after drag`() {
        val source = browserSource()
        val indicator = projectFile(
            "app/src/main/java/com/leapsea/aibrowser/ui/tabs/TabDropIndicatorView.kt",
            "src/main/java/com/leapsea/aibrowser/ui/tabs/TabDropIndicatorView.kt",
        ).readText()

        // 高度动画和主题色横线共同表达准确落点，ENDED 负责恢复所有临时样式。
        assertTrue(indicator.contains("const val ACTIVE_HEIGHT_DP = 12"))
        assertTrue(indicator.contains("canvas.drawRoundRect("))
        assertTrue(source.contains("DragEvent.ACTION_DRAG_ENDED"))
        assertTrue(source.contains("clearTabDropIndicator()"))
    }

    // Tab 面板拖拽逻辑已从 BrowserActivity 拆入 TabPanelController。
    private fun browserSource(): String = projectFile(
        "app/src/main/java/com/leapsea/aibrowser/ui/browser/TabPanelController.kt",
        "src/main/java/com/leapsea/aibrowser/ui/browser/TabPanelController.kt",
    ).readText()

    // 双路径兼容仓库根目录和 app 模块目录，不扩大测试的业务范围。
    private fun projectFile(vararg candidates: String): File =
        candidates.map(::File).firstOrNull(File::isFile) ?: error("Missing ${candidates.joinToString()}")
}
