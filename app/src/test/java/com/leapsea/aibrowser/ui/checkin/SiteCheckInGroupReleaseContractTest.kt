package com.leapsea.aibrowser.ui.checkin

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SiteCheckInGroupReleaseContractTest {
    // Profile 数据清理必须在 Coordinator 取消后发生，避免临时签到 WebView 触碰已释放的数据分区。
    @Test
    fun `group release cancels check in before clearing profile data`() {
        val source = sourceFile("java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt").readText()
        val blockStart = source.indexOf("beforeGroupReleased =")
        val blockEnd = source.indexOf("onGroupDeleted =", blockStart)
        val block = source.substring(blockStart, blockEnd)

        // 截取单个回调而非全文件 contains，避免其他位置的相同行掩盖顺序回归。
        val cancelIndex = block.indexOf("siteCheckInCoordinator.onTargetGroupRemoved")
        val clearIndex = block.indexOf("clearBrowsingData")
        // 两个索引均需存在，避免缺失符号以 -1 偶然满足纯大小比较。
        assertTrue(cancelIndex >= 0 && clearIndex >= 0 && cancelIndex < clearIndex)
    }

    private fun sourceFile(path: String): File {
        // 支持 Gradle 从 app 模块或仓库根执行，避免资源契约随工作目录失效。
        return listOf(File("src/main/$path"), File("app/src/main/$path")).firstOrNull(File::isFile)
            ?: error("Missing source: $path")
    }
}
