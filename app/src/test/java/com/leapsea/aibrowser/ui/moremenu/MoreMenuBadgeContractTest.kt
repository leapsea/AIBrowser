package com.leapsea.aibrowser.ui.moremenu

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 角标规格由 MoreMenuButton 统一管理，下载页的同类导航按钮不各自定义坐标。 */
class MoreMenuBadgeContractTest {

    @Test
    fun `badge uses an unclipped adaptive top end container`() {
        val source = source("ui/moremenu/MoreMenuButton.kt")
        val icon = source.substringAfter("private fun addIcon")
            .substringBefore("private fun addLabel")

        // 角标位于 48dp 图标画布内，宽度随数字增长，不再依赖会被裁切的负边距。
        assertTrue(icon.contains("minWidth = dp(16)"))
        assertTrue(icon.contains("FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(16), Gravity.TOP or Gravity.END)"))
        assertTrue(icon.contains("addView(container, LayoutParams(dp(48), dp(26)))"))
        assertFalse(icon.contains("marginEnd = -"))
        assertFalse(icon.contains("FrameLayout.LayoutParams(dp(22), dp(16)"))
    }

    @Test
    fun `all counted download navigation buttons share badge behavior`() {
        val button = source("ui/moremenu/MoreMenuButton.kt")
        val downloads = source("ui/downloads/DownloadManagementActivity.kt")

        // 计数为零隐藏，超长计数压缩为 99+；TalkBack 仍使用未截断的真实数量。
        assertTrue(button.contains("badgeCount = count.coerceAtLeast(0)"))
        assertTrue(button.contains("badgeCount > MAX_BADGE_COUNT"))
        assertTrue(button.contains("more_menu_badge_content_description"))
        assertTrue(downloads.contains("activeButton.setBadgeCount(queued + running)"))
        assertTrue(downloads.contains("completedButton.setBadgeCount"))
        assertTrue(downloads.contains("failedButton.setBadgeCount"))
    }

    private fun source(relativePath: String): String =
        // 兼容仓库根目录与 app 模块目录两种 Gradle 工作目录。
        listOf(File("src/main/java/com/leapsea/aibrowser/$relativePath"), File("app/src/main/java/com/leapsea/aibrowser/$relativePath"))
            .firstOrNull(File::isFile)?.readText() ?: error("Missing $relativePath")
}
