package com.leapsea.aibrowser.ui.base

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class BaseChildActivityContractTest {
    @Test
    fun `shared shell owns child page navigation title actions and content styling`() {
        val document = document("res/layout/activity_base_child.xml")
        val toolbar = element(document, "child_page_toolbar")
        val back = element(document, "child_page_back")
        val title = element(document, "child_page_title")
        val subtitle = element(document, "child_page_subtitle")
        val iconAction = element(document, "child_page_icon_action")
        val textAction = element(document, "child_page_text_action")
        val content = element(document, "child_page_content")

        assertEquals("46dp", toolbar.getAttribute("android:layout_height"))
        assertEquals("48dp", back.getAttribute("android:layout_width"))
        assertEquals("19sp", title.getAttribute("android:textSize"))
        assertEquals("12sp", subtitle.getAttribute("android:textSize"))
        assertEquals("48dp", iconAction.getAttribute("android:layout_height"))
        assertEquals("48dp", textAction.getAttribute("android:layout_height"))
        assertEquals("@color/bottom_chrome", content.getAttribute("android:background"))
    }

    @Test
    fun `all conventional child pages inherit the shared shell without local toolbar copies`() {
        val activities = listOf(
            "settings/SettingsActivity.kt",
            "search/SearchEngineManagementActivity.kt",
            "bookmarks/BookmarkManagementActivity.kt",
            "downloads/DownloadManagementActivity.kt",
            "networkrequests/NetworkRequestActivity.kt",
        )
        activities.forEach { name ->
            val source = file("java/com/leapsea/aibrowser/ui/$name").readText()
            assertTrue("$name must inherit BaseChildActivity", source.contains(": BaseChildActivity()"))
            assertTrue("$name must install content through the shell", source.contains("setChildContentView("))
        }

        val bodyLayouts = listOf(
            "activity_settings.xml",
            "activity_search_engine_management.xml",
            "activity_bookmark_management.xml",
            "activity_download_management.xml",
            "activity_network_requests.xml",
        )
        bodyLayouts.forEach { name ->
            val body = file("res/layout/$name").readText()
            assertFalse("$name must not declare a local back button", body.contains("android:src=\"@drawable/ic_back\""))
            assertFalse("$name must not freeze a second 56dp toolbar", body.contains("child_page_toolbar"))
        }
    }

    private fun document(relativePath: String) = DocumentBuilderFactory.newInstance()
        .newDocumentBuilder()
        .parse(file(relativePath))

    private fun element(document: org.w3c.dom.Document, id: String): Element {
        val nodes = document.getElementsByTagName("*")
        return List(nodes.length) { nodes.item(it) as Element }
            .single { it.getAttribute("android:id") == "@+id/$id" }
    }

    private fun file(relativePath: String): File {
        val module = File("src/main/$relativePath")
        val root = File("app/src/main/$relativePath")
        return when {
            module.exists() -> module
            root.exists() -> root
            else -> error("Missing $relativePath")
        }
    }
}
