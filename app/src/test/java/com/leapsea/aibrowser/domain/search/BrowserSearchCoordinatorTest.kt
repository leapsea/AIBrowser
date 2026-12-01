package com.leapsea.aibrowser.domain.search

import com.leapsea.aibrowser.domain.navigation.AddressBarActionPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 验证搜索会话编排不依赖 Android Runtime，并严格区分当前页引擎与应用默认引擎。
 * 可变仓储替身只模拟同步读取失败，不把 SQLite 行为带入领域单测。
 */
class BrowserSearchCoordinatorTest {
    private val first = SearchEngine("first", "First", "https://first.test/?q={query}", 0)
    private val second = SearchEngine("second", "Second", "https://second.test/?q={query}", 1)

    @Test
    fun `current search page engine takes precedence over application default`() {
        val coordinator = coordinator(selectedId = first.id)

        coordinator.resolvePage("https://second.test/?q=active", currentPageInternal = false)

        assertEquals(
            "https://second.test/?q=next",
            coordinator.targetForCurrentSearch("next"),
        )
    }

    @Test
    fun `ordinary page search uses explicit application default`() {
        val coordinator = coordinator(selectedId = second.id)

        assertEquals(
            "https://second.test/?q=hello%20world",
            coordinator.targetForCurrentSearch("hello world"),
        )
        // 选中文本搜索也必须忽略其他 Tab 的临时搜索上下文。
        assertEquals(
            "https://second.test/?q=selected",
            coordinator.targetForDefaultSearch("selected"),
        )
    }

    @Test
    fun `repository failure clears stale page context and disables search target`() {
        val repository = FakeSearchEngineRepository(listOf(first, second))
        val coordinator = BrowserSearchCoordinator(repository, FakeSelectionRepository(second.id))
        coordinator.resolvePage("https://first.test/?q=stale", currentPageInternal = false)
        repository.failure = IllegalStateException("storage unavailable")

        assertNull(coordinator.resolvePage("https://first.test/?q=new", currentPageInternal = false))
        assertNull(coordinator.targetForCurrentSearch("fallback forbidden"))
        assertEquals(
            "https://plain.test/",
            coordinator.visibleAddress("https://plain.test/", currentPageInternal = false),
        )
    }

    @Test
    fun `resolved query drives address action and visible address without replacing real url`() {
        val coordinator = coordinator(selectedId = first.id)
        coordinator.resolvePage("https://first.test/?q=hello%20world", currentPageInternal = false)

        assertEquals(
            AddressBarActionPolicy.Action.RELOAD,
            coordinator.addressBarAction(
                input = "hello world",
                currentUrl = "https://first.test/?q=hello%20world",
                currentPageInternal = false,
            ),
        )
        assertEquals(
            "hello world",
            coordinator.visibleAddress("https://first.test/?q=hello%20world", currentPageInternal = false),
        )
        // 内部首页必须撤销前一页 query，避免 Tab 切换后显示旧草稿。
        assertNull(coordinator.resolvePage("https://internal.test/", currentPageInternal = true))
        assertEquals("", coordinator.visibleAddress("https://internal.test/", currentPageInternal = true))
    }

    @Test
    fun `engine switch rejects absolute url draft and keeps committed query for blank draft`() {
        val coordinator = coordinator(selectedId = first.id)

        assertNull(coordinator.targetForEngineSwitch("https://target.test/", "committed", second))
        assertEquals(
            "https://second.test/?q=committed",
            coordinator.targetForEngineSwitch("   ", "committed", second),
        )
    }

    private fun coordinator(selectedId: String?): BrowserSearchCoordinator = BrowserSearchCoordinator(
        FakeSearchEngineRepository(listOf(first, second)),
        FakeSelectionRepository(selectedId),
    )

    /** 可变故障用于验证协调器不会在仓储失效后沿用旧 query。 */
    private class FakeSearchEngineRepository(
        private val engines: List<SearchEngine>,
    ) : SearchEngineRepository {
        var failure: RuntimeException? = null

        override fun list(): List<SearchEngine> {
            failure?.let { throw it }
            return engines
        }

        override fun add(name: String, searchUrlTemplate: String): SearchEngine = error("not used")
        override fun update(id: String, name: String, searchUrlTemplate: String): SearchEngine = error("not used")
        override fun delete(id: String) = error("not used")
        override fun reorder(idsInDisplayOrder: List<String>) = error("not used")
    }

    private class FakeSelectionRepository(
        private val selectedId: String?,
    ) : SearchEngineSelectionRepository {
        // 本组用例只覆盖读路径，任何意外写入都应立即使测试失败。
        override fun loadSelectedId(): String? = selectedId
        override fun saveSelectedId(id: String) = error("not used")
        override fun clearSelectedId() = error("not used")
    }
}
