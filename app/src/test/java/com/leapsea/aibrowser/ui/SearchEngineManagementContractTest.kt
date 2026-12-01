package com.leapsea.aibrowser.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class SearchEngineManagementContractTest {
    // 本测试不尝试模拟平台拖放；它锁定资源和行为拼接点，设备交互留给后续仪器测试。
    @Test
    fun `management screen is a compact list with explicit actions`() {
        // 解析最终 XML 资源，防止 Activity 动态代码变化时悄悄重新引入全宽编辑删除按钮。
        val management = document("res/layout/activity_search_engine_management.xml")
        val shell = document("res/layout/activity_base_child.xml")
        // item 单独解析，避免管理页容器同样使用 LinearLayout 时误命中行尺寸。
        val item = document("res/layout/item_search_engine.xml")
        val managementText = layoutFile("res/layout/activity_search_engine_management.xml").readText()

        // 标题栏由所有子页面共享的壳层提供；新增入口复用统一的 48dp 图标操作位。
        val headers = elements(shell, "LinearLayout").filter {
            it.getAttribute("android:id") == "@+id/child_page_toolbar"
        }
        assertEquals(1, headers.size)
        assertEquals("46dp", headers.single().getAttribute("android:layout_height"))
        assertTrue(layoutFile("java/com/leapsea/aibrowser/ui/search/SearchEngineManagementActivity.kt").readText()
            .contains("setChildIconAction(R.drawable.ic_add, R.string.search_engine_add)"))
        // 数量摘要会让紧凑列表顶部变得冗余，因此结构上不能复活该控件。
        assertFalse(managementText.contains("search_engine_summary"))
        assertFalse(managementText.contains("<Button"))

        // 行的 64dp 内容区保留 48dp 手柄、48dp 默认选择和更多菜单三个独立触点。
        val content = elements(item, "LinearLayout").single {
            it.getAttribute("android:id") == "@+id/search_engine_row_content"
        }
        val dragHandle = elements(item, "ImageButton").single {
            it.getAttribute("android:id") == "@+id/search_engine_drag_handle"
        }
        assertEquals("64dp", content.getAttribute("android:layout_height"))
        assertEquals("48dp", dragHandle.getAttribute("android:layout_width"))
        assertEquals("48dp", dragHandle.getAttribute("android:layout_height"))
        // 48dp 手柄满足最小触控目标；行高保持64dp以容纳标题、URL和默认状态。
        assertTrue(layoutFile("res/layout/item_search_engine.xml").readText().contains("@+id/search_engine_drag_handle"))
        assertTrue(layoutFile("res/layout/item_search_engine.xml").readText().contains("@+id/search_engine_default"))
        assertTrue(layoutFile("res/layout/item_search_engine.xml").readText().contains("@+id/search_engine_more"))
    }

    @Test
    fun `activity keeps drag default and accessibility contracts independent`() {
        // 代码契约锁定排序仅从手柄启动、Drop 后持久化，以及默认选择只写稳定 ID。
        val source = layoutFile("java/com/leapsea/aibrowser/ui/search/SearchEngineManagementActivity.kt").readText()
        val viewModel = layoutFile("java/com/leapsea/aibrowser/ui/search/SearchEngineManagementViewModel.kt").readText()
        // Row content 不是 drag source，确保点击默认项不会在手势竞争中触发排序。
        assertTrue(source.contains("search_engine_drag_handle"))
        assertTrue(source.contains("setOnLongClickListener { beginDrag(row) }"))
        assertTrue(source.contains("viewModel.reorder(ids)"))
        assertTrue(viewModel.contains("repository.reorder(ids)"))
        // 默认持久化使用 ID，使重排后的相同引擎仍保持选中，而非被新的首行取代。
        assertTrue(source.contains("viewModel.selectDefault(id)"))
        assertTrue(viewModel.contains("selectionRepository.saveSelectedId(id)"))
        // 平台读屏动作不依赖 RecyclerView，因此无新增第三方 UI 依赖也可重新排序。
        assertTrue(source.contains("MOVE_UP_ACTION_ID") && source.contains("MOVE_DOWN_ACTION_ID"))
        assertTrue(viewModel.contains("replacementAfterDelete"))
        assertTrue(source.contains("search_engine_drag_handle_named"))
        assertTrue(source.contains("search_engine_default_selected_description"))
        // 平台拒绝启动或用户取消时都必须丢弃临时 View 顺序，不能误报一次保存成功。
        assertTrue(source.contains("dragOriginalIds = displayedIds()"))
        assertTrue(source.contains("if (!started) finishDrag(restoreOriginal = true)"))
        assertTrue(source.contains("finishDrag(restoreOriginal = !event.result || !dragPersisted)"))
    }

    private fun document(relativePath: String) = DocumentBuilderFactory.newInstance()
        // Android layout XML 以普通 DOM 解析即可，无需启动设备或加载主题资源。
        .newDocumentBuilder()
        .parse(layoutFile(relativePath))

    private fun elements(document: org.w3c.dom.Document, tagName: String): List<Element> {
        // DOM 查询集中在这里，断言仅表达产品布局而不重复文件查找细节。
        val nodes = document.getElementsByTagName(tagName)
        return List(nodes.length) { nodes.item(it) as Element }
    }

    private fun layoutFile(relativePath: String): File {
        // 支持 Gradle 从 app 模块或仓库根运行，避免 CI 的 working directory 差异掩盖契约失败。
        val fromModule = File("src/main/$relativePath")
        val fromRepository = File("app/src/main/$relativePath")
        return when {
            fromModule.isFile -> fromModule
            fromRepository.isFile -> fromRepository
            else -> error("Could not find $relativePath from ${File(".").absolutePath}")
        }
    }
}
