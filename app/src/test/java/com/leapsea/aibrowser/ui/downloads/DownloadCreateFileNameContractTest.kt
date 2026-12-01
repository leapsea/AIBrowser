package com.leapsea.aibrowser.ui.downloads

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 新建任务应随 URL 生成默认名，但用户自定义名称始终具有更高优先级。 */
class DownloadCreateFileNameContractTest {

    @Test
    fun `url edits update only an untouched automatic suggestion`() {
        val source = source("ui/downloads/DownloadManagementActivity.kt")
        val dialog = source.substringAfter("private fun showCreateDialog")
            .substringBefore("private fun bindDestination")

        // URL 键入和粘贴共用 TextWatcher，不再为粘贴入口维护第二套文件名逻辑。
        assertTrue(dialog.contains("urlInput.addTextChangedListener"))
        assertTrue(dialog.contains("synchronizeSuggestedName(value?.toString().orEmpty())"))
        assertFalse(dialog.contains("if (nameInput.text.isNullOrBlank()) suggestedName(value)"))

        // 只有空名或当前自动建议才可替换，手工输入的名称不得被 URL 继续变化覆盖。
        assertTrue(dialog.contains("currentName.isBlank() || currentName == autoSuggestedName"))
        assertTrue(dialog.contains("if (!mayReplace) return"))
        assertTrue(source.contains("DownloadFileNamePolicy.suggest(null, url, null)"))
    }

    private fun source(relativePath: String): String =
        // 兼容仓库根目录与 app 模块目录两种 Gradle 工作目录。
        listOf(File("src/main/java/com/leapsea/aibrowser/$relativePath"), File("app/src/main/java/com/leapsea/aibrowser/$relativePath"))
            .firstOrNull(File::isFile)?.readText() ?: error("Missing $relativePath")
}
