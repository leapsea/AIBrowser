package com.leapsea.aibrowser.domain.bottomsheet

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 将默认贴边与同步提交约束留在无 Android 运行时依赖的测试中，便于低成本回归验证。
 * SharedPreferences 的真实写入失败由设置页集成场景负责，这里锁定适配器必须暴露失败的实现前提。
 */
class BottomSheetPresentationSettingsContractTest {
    @Test
    fun `missing presentation preference defaults to edge to edge bottom sheets`() {
        // 缺失 key 的新安装直接采用贴边外缘，不能依赖 SharedPreferences 预先写入默认值。
        assertTrue(BottomSheetPresentationSettings().edgeToEdge)
    }

    @Test
    fun `explicit presentation choices retain their saved value`() {
        // false 是用户主动保留悬浮态的选择，不能被默认值或 UI 泛化逻辑覆盖。
        assertTrue(BottomSheetPresentationSettings(edgeToEdge = true).edgeToEdge)
        assertFalse(BottomSheetPresentationSettings(edgeToEdge = false).edgeToEdge)
    }

    @Test
    fun `presentation adapter preserves old storage identity and uses synchronous commit`() {
        val adapter = sourceFile("data/bottomsheet/SharedPreferencesBottomSheetPresentationSettingsRepository.kt")

        // 泛化名称不得迁移键，否则旧用户显式关闭的浮动样式会被错误重置为默认贴边。
        assertTrue(adapter.contains("tab_list_presentation_settings"))
        assertTrue(adapter.contains("edge_to_edge"))
        // 设置页只有收到失败信号才能重读真实值并回滚，而 apply() 无法提供该同步结果。
        assertTrue(adapter.contains(".commit()"))
        assertTrue(adapter.contains("getBoolean(KEY_EDGE_TO_EDGE, true)"))
    }

    private fun sourceFile(relativePath: String): String = listOf(
        File("src/main/java/com/leapsea/aibrowser/$relativePath"),
        File("app/src/main/java/com/leapsea/aibrowser/$relativePath"),
    ).firstOrNull(File::isFile)?.readText() ?: error("Missing source: $relativePath")
}
