package com.leapsea.aibrowser.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * ListView 行内的 Switch 默认可获焦点，会让 ListView 不再分发整行点击（订阅管理曾因此无法打开更新/删除菜单）。
 * 依赖整行点击的列表行必须在根节点阻止子项抢焦点。
 */
class ListRowSwitchFocusContractTest {
    @Test
    fun `ad block subscription row keeps whole row clickable`() {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(resource("layout/item_ad_block_subscription.xml")).documentElement
        assertEquals("blocksDescendants", root.getAttribute("android:descendantFocusability"))
    }

    private fun resource(relativePath: String): File =
        listOf(File("src/main/res/$relativePath"), File("app/src/main/res/$relativePath"))
            .firstOrNull(File::exists) ?: error("Missing app/src/main/res/$relativePath")
}
