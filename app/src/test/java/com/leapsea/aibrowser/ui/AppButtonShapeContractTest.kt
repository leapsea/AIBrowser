package com.leapsea.aibrowser.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 锁定应用自有按钮的统一圆角状态面；列表行、分段控件与系统对话框由各自容器语义负责。
 * 测试覆盖 XML、运行时创建控件、内置首页与桌面组件，避免局部改版后重新混入平台默认形状。
 */
class AppButtonShapeContractTest {
    @Test
    fun `layout buttons use app owned rounded backgrounds`() {
        val roundedStyles = setOf(
            "@style/AppTextActionButton",
            "@style/NetworkRequestFilterButton",
            "@style/SettingsDangerButton",
            "@style/SettingsPrimaryButton",
            "@style/SettingsSecondaryButton",
            // 设置跳转条目：圆角按压背景定义在样式中。
            "@style/SettingsNavigationRow",
        )
        layoutFiles().forEach { file ->
            val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            listOf("Button", "ImageButton").forEach { tag ->
                val nodes = document.getElementsByTagName(tag)
                repeat(nodes.length) { index ->
                    val button = nodes.item(index) as Element
                    val id = button.getAttribute("android:id").ifBlank { "$tag[$index]" }
                    val background = button.getAttribute("android:background")
                    val style = button.getAttribute("style")
                    assertFalse("${file.name}#$id 仍使用无边界平台状态", background.contains("selectableItemBackground"))
                    assertTrue(
                        "${file.name}#$id 缺少应用圆角背景",
                        background.startsWith("@drawable/") || style in roundedStyles,
                    )
                }
            }
        }

        val styles = resource("values/styles.xml").readText()
        roundedStyles.forEach { style ->
            val name = style.removePrefix("@style/")
            val block = styles.substringAfter("<style name=\"$name\"").substringBefore("</style>")
            assertTrue("$name 未绑定 drawable 背景", block.contains("android:background"))
        }
    }

    @Test
    fun `runtime home and widget actions share rounded state surfaces`() {
        // 主题色板的运行时 View 已拆入外观分区绑定器，契约跟随真实所有者。
        val settings = source("ui/settings/AppearanceSettingsSection.kt")
        val bookmarks = source("ui/bookmarks/BookmarkManagementActivity.kt")
        val searchTabs = source("ui/browser/SearchEngineTabsController.kt")
        assertTrue(settings.contains("setBackgroundResource(R.drawable.bg_toolbar_action_state)"))
        assertTrue(bookmarks.contains("setBackgroundResource(R.drawable.bg_toolbar_action_state)"))
        // 搜索候选的运行时 View 已下沉到专用 Controller，契约应跟随真实所有者。
        assertTrue(searchTabs.contains("setBackgroundResource(R.drawable.bg_toolbar_action_state)"))

        val home = resource("../assets/home/index.html").readText()
        assertTrue(cssRule(home, ".search-shell button").contains("border-radius: 12px;"))
        assertTrue(cssRule(home, ".search-shell button:active").contains("background: var(--primary-soft);"))
        assertTrue(cssRule(home, ".folder-dialog-action").contains("border-radius: 10px;"))
        assertTrue(cssRule(home, ".bookmark-card").contains("border-radius: 12px;"))

        val widgetActionIds = setOf(
            "@+id/widget_pause",
            "@+id/widget_action_browser",
            "@+id/widget_action_search",
            "@+id/widget_action_bookmarks",
            "@+id/widget_action_downloads",
        )
        // 紧凑和展开桌面组件共享同一操作集，任一尺寸不能退回平台默认状态面。
        listOf("widget_automation_compact.xml", "widget_automation_expanded.xml").forEach { name ->
            val document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(resource("layout/$name"))
            val nodes = document.getElementsByTagName("ImageView")
            // 布局还包含不可点的装饰图像，只对受控 ID 集执行按钮形状断言。
            repeat(nodes.length) { index ->
                val action = nodes.item(index) as Element
                if (action.getAttribute("android:id") in widgetActionIds) {
                    // drawable 是 RemoteViews 可交付的真实资源，不接受仅在 Activity 主题中生效的 style 替代。
                    assertTrue(
                        "$name 未给桌面组件操作添加圆角状态",
                        action.getAttribute("android:background") == "@drawable/bg_toolbar_action_state",
                    )
                }
            }
        }
    }

    // 只匹配独立选择器，避免误把逗号选择器组中的样式当成目标控件契约。
    private fun cssRule(document: String, selector: String): String {
        val opening = Regex("(?m)^\\s*${Regex.escape(selector)}\\s*\\{").findAll(document)
            .firstOrNull { match ->
                document.substring(0, match.range.first)
                    .lineSequence()
                    .lastOrNull { it.isNotBlank() }
                    ?.trimEnd()
                    ?.endsWith(',') != true
            } ?: error("Could not find exact CSS rule for selector '$selector'")
        return document.substring(opening.range.first, document.indexOf('}', opening.range.last + 1) + 1)
    }

    @Test
    fun `app buttons are flat without material elevation shadow`() {
        // 扁平色块背景配合 Material 默认阴影会出现悬浮感，主题与共享按钮样式统一关闭阴影。
        val styles = resource("values/styles.xml").readText()
        // 基础样式：关闭按压抬升动画并把静止阴影置零。
        val flat = styles.substringAfter("<style name=\"AppFlatButton\"").substringBefore("</style>")
        assertTrue(flat.contains("<item name=\"android:stateListAnimator\">@null</item>"))
        assertTrue(flat.contains("<item name=\"android:elevation\">0dp</item>"))
        // 主题默认按钮样式覆盖未声明 style、只设置背景的 Button。
        val theme = styles.substringAfter("<style name=\"Theme.AIBrowser\"").substringBefore("</style>")
        assertTrue(theme.contains("<item name=\"android:buttonStyle\">@style/AppFlatButton</item>"))
        // 显式声明 style 的共享按钮不经过主题默认样式，需各自继承扁平基础样式。
        listOf("SettingsPrimaryButton", "SettingsSecondaryButton", "SettingsDangerButton").forEach { name ->
            assertTrue("$name 必须继承 AppFlatButton", styles.contains("<style name=\"$name\" parent=\"AppFlatButton\">"))
        }
    }

    private fun layoutFiles(): List<File> = resource("layout").listFiles()
        ?.filter { it.isFile && it.extension == "xml" }
        .orEmpty()

    private fun resource(relativePath: String): File =
        locate("src/main/res/$relativePath", "app/src/main/res/$relativePath")

    private fun source(relativePath: String): String = locate(
        "src/main/java/com/leapsea/aibrowser/$relativePath",
        "app/src/main/java/com/leapsea/aibrowser/$relativePath",
    ).readText()

    private fun locate(modulePath: String, repositoryPath: String): File =
        listOf(File(modulePath), File(repositoryPath)).firstOrNull(File::exists)
            ?: error("Missing $repositoryPath")
}
