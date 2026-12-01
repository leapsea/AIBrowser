package com.leapsea.aibrowser.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 锁定浏览器导出入口与外跳确认的静态安全边界。
 * Manifest 契约验证系统入口，源码契约只验证 Activity 和 Controller 的职责归属。
 */
class BrowserRegistrationContractTest {
    @Test
    fun `browser activity registers browsable http and https view filter`() {
        val manifest = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(projectFile("src/main/AndroidManifest.xml"))
        val activities = manifest.getElementsByTagName("activity")
        val browser = List(activities.length) { activities.item(it) as Element }
            .single { it.getAttribute("android:name") == ".ui.browser.BrowserActivity" }
        val filters = browser.getElementsByTagName("intent-filter")
        val viewFilter = List(filters.length) { filters.item(it) as Element }.single { filter ->
            filter.getElementsByTagName("action").let { actions ->
                List(actions.length) { actions.item(it) as Element }
                    .any { it.getAttribute("android:name") == "android.intent.action.VIEW" }
            }
        }
        val categories = viewFilter.getElementsByTagName("category").let { nodes ->
            List(nodes.length) { (nodes.item(it) as Element).getAttribute("android:name") }.toSet()
        }
        val schemes = viewFilter.getElementsByTagName("data").let { nodes ->
            List(nodes.length) { (nodes.item(it) as Element).getAttribute("android:scheme") }.toSet()
        }

        assertEquals(
            setOf("android.intent.category.DEFAULT", "android.intent.category.BROWSABLE"),
            categories,
        )
        assertEquals(setOf("http", "https"), schemes)
        assertEquals("true", browser.getAttribute("android:exported"))

        val source = projectFile("src/main/java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt").readText()
        assertTrue(source.contains("handleBrowserViewIntent(intent)"))
        assertTrue(source.contains("override fun onNewIntent(intent: Intent)"))
        assertTrue(source.contains("BrowserViewIntentPolicy.resolve("))
        assertTrue(source.contains("tabManager.createTabInNewGroup(target)"))

        val tabManager = projectFile("src/main/java/com/leapsea/aibrowser/ui/tabs/TabSessionManager.kt").readText()
        assertTrue(tabManager.contains("fun createTabInNewGroup("))
        assertTrue(tabManager.contains("val group = createGroup(nextDefaultGroupName())"))
        assertTrue(tabManager.contains("return createTabInGroup(group.id, url, title, select = true)"))
    }

    @Test
    fun `external navigation delegates platform confirmation and closes every page lifecycle boundary`() {
        val activity = projectFile("src/main/java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt").readText()
        val controller = projectFile(
            "src/main/java/com/leapsea/aibrowser/ui/browser/BrowserExternalNavigationController.kt",
        ).readText()

        // Activity 只保留 WebView 可见性边界，不再自行保管 token 或 Dialog。
        assertTrue(activity.contains("externalNavigationController.request(tabId, rawUrl)"))
        assertTrue(activity.contains("externalNavigationController.cancelForTab(tabId)"))
        assertTrue(activity.contains("externalNavigationController.onActiveTabChanged(tab.id)"))
        assertTrue(activity.contains("externalNavigationController.clear()"))
        // 控制器继续使用受限 Intent 规则与 latest-wins 协调器，不放宽原安全语义。
        assertTrue(controller.contains("ExternalNavigationIntentPolicy.parse(rawUrl)"))
        assertTrue(controller.contains("LatestExternalNavigationCoordinator"))
        assertTrue(controller.contains("PackageManager.MATCH_DEFAULT_ONLY"))
        assertTrue(controller.contains("Intent.createChooser("))
        assertTrue(controller.contains("if (!isSourceVisible(confirmed.sourceTabId))"))
    }

    private fun projectFile(path: String): File =
        listOf(File(path), File("app/$path")).firstOrNull(File::isFile)
            ?: error("Missing $path")
}
