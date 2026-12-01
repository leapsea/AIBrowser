package com.leapsea.aibrowser.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * TextureView 在构造时拒绝任何 background，布局中设置会让 Activity inflate 直接崩溃（扫码页曾因此闪退）。
 * 需要底色时只能放在外层容器上。
 */
class TextureViewBackgroundContractTest {
    @Test
    fun `texture views never declare a background`() {
        layoutFiles().forEach { file ->
            val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
                .getElementsByTagName("TextureView")
            repeat(nodes.length) { index ->
                val view = nodes.item(index) as Element
                assertEquals(
                    "${file.name}#${view.getAttribute("android:id")} 的 TextureView 不能设置 background",
                    "",
                    view.getAttribute("android:background"),
                )
            }
        }
    }

    @Test
    fun `scan page keeps its dark backdrop on the root container`() {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(resource("layout/activity_scan.xml")).documentElement
        assertTrue(root.getAttribute("android:background").isNotEmpty())
    }

    private fun layoutFiles(): List<File> = resource("layout").listFiles()
        ?.filter { it.isFile && it.extension == "xml" }
        .orEmpty()

    private fun resource(relativePath: String): File =
        listOf(File("src/main/res/$relativePath"), File("app/src/main/res/$relativePath"))
            .firstOrNull(File::exists) ?: error("Missing app/src/main/res/$relativePath")
}
