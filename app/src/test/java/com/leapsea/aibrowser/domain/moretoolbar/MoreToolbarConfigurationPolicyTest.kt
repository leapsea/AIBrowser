package com.leapsea.aibrowser.domain.moretoolbar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 旧版工具配置须显露新目录项，同时尊重新版用户主动禁用的状态。
 * 同一套断言覆盖旧 ID 过滤、默认启用和稳定排序，避免工具升级重置布局。
 */
class MoreToolbarConfigurationPolicyTest {
    @Test
    fun `reconcile keeps saved order appends new tools and removes unknown ids`() {
        // 模拟旧版配置还包含已经删除的工具，扫描入口必须随新目录自动出现。
        val result = MoreToolbarConfigurationPolicy.reconcile(
            catalog(),
            savedOrder = listOf("downloads", "removed", "settings"),
            savedEnabled = setOf("downloads", "removed"),
        )

        assertEquals(listOf("downloads", "settings", "bookmarks", "scan"), result.orderedToolIds)
        assertEquals(setOf("downloads", "settings", "bookmarks", "scan"), result.enabledToolIds)
    }

    @Test
    fun `saved opt out keeps scanner disabled after the catalog is known`() {
        // 扫描入口一旦写入用户布局，后续读取不得重新打开被用户关闭的入口。
        val result = MoreToolbarConfigurationPolicy.reconcile(
            catalog(),
            savedOrder = listOf("settings", "bookmarks", "downloads", "scan"),
            savedEnabled = setOf("settings", "bookmarks", "downloads"),
        )
        assertTrue("scan" !in result.enabledToolIds)
    }

    @Test
    fun `required settings entry is restored and last enabled tool cannot be removed`() {
        // 设置入口是保底工具；空选择不应让更多菜单变成不可恢复的空面板。
        val restored = MoreToolbarConfigurationPolicy.reconcile(
            catalog(),
            savedOrder = listOf("bookmarks", "downloads", "settings"),
            savedEnabled = emptySet(),
        )
        assertTrue("settings" in restored.enabledToolIds)

        val one = MoreToolbarConfiguration(listOf("settings", "bookmarks"), setOf("settings"))
        assertEquals(one, MoreToolbarConfigurationPolicy.move(one, "settings", enabled = false))
    }

    @Test
    fun `move updates section and insertion order without duplicating ids`() {
        // 用户重排只移动指定工具，扫码目录加入后也不影响已有相对顺序。
        val original = MoreToolbarConfiguration(
            listOf("settings", "bookmarks", "downloads"),
            setOf("settings", "bookmarks"),
        )
        val moved = MoreToolbarConfigurationPolicy.move(
            original,
            toolId = "downloads",
            enabled = true,
            beforeToolId = "bookmarks",
        )

        assertEquals(listOf("settings", "downloads", "bookmarks"), moved.orderedToolIds)
        assertEquals(setOf("settings", "bookmarks", "downloads"), moved.enabledToolIds)
    }

    private fun catalog() = MoreToolbarCatalog(
        schemaVersion = 1,
        columns = 5,
        tools = listOf(
            tool("bookmarks"),
            tool("downloads"),
            tool("settings", required = true),
            tool("scan"),
        ),
    )

    private fun tool(id: String, required: Boolean = false) = MoreToolbarToolDefinition(
        id = id,
        viewIdResourceName = "more_${id}_button",
        labelResourceName = "label_$id",
        iconResourceName = "icon_$id",
        kind = MoreToolbarToolKind.ACTION,
        enabledByDefault = true,
        required = required,
    )
}
