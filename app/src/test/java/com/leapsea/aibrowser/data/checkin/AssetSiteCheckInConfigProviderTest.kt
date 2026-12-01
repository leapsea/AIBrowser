package com.leapsea.aibrowser.data.checkin

import com.leapsea.aibrowser.core.AppError
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 资产契约同时检查正向加载和负向拒绝。
 * 负向断言很重要：若 parser 仅忽略 fallback/retry，
 * 未来的远程配置仍可能让产品语义与用户预期漂移。
 */
class AssetSiteCheckInConfigProviderTest {
    // 正向资产先走生产解析器，负向测试再只改变一个字段，确保失败原因可定位。
    @Test
    fun `built in config is standalone https and contains no scheduling fields`() {
        val json = assetFile().readText()
        val root = JSONObject(json)
        // 通过生产 Provider 加载，避免测试只验 JSON 外形而绕过校验逻辑。
        val config = AssetSiteCheckInConfigProvider(json).load("nodeloc")

        assertEquals("https://www.nodeloc.com/latest", config.entryUrl)
        assertEquals(20_000L, config.executionTimeoutMs)
        listOf("enabled", "initialDelayMs", "fallbackIntervalMs", "retry").forEach {
            // 字段必须不存在，不接受 false/0 这类表面关闭但仍保留能力的形式。
            assertFalse(root.has(it))
        }
    }

    @Test
    fun `provider rejects fallback and retry fields instead of ignoring them`() {
        listOf("fallbackIntervalMs" to 600000, "retry" to true).forEach { (field, value) ->
            // 分别覆盖旧兜底字段和通用重试字段，保护两种回归路径。
            val root = JSONObject(assetFile().readText()).put(field, value)

            val error = runCatching { AssetSiteCheckInConfigProvider(root.toString()) }.exceptionOrNull()

            assertTrue(error is AppError.InvalidInput)
        }
    }

    private fun assetFile(): File {
        // Gradle 可从仓库根或 app 模块启动，路径兼容不改变被验证资产。
        // 两个候选都指向同一受版本控制资产，不使用临时副本掩盖工作区变更。
        val fromModule = File("src/main/assets/automation/nodeloc_check_in_v1.json")
        val fromRepository = File("app/src/main/assets/automation/nodeloc_check_in_v1.json")
        return when {
            fromModule.isFile -> fromModule
            fromRepository.isFile -> fromRepository
            else -> error("NodeLoc check-in asset not found")
        }
    }
}
