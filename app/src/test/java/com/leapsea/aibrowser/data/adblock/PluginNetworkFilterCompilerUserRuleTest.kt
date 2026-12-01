package com.leapsea.aibrowser.data.adblock

import com.leapsea.aibrowser.domain.adblock.NetworkFilterDecision
import com.leapsea.aibrowser.domain.adblock.NetworkFilterRequest
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRule
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRuleAction
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRuleScope
import com.leapsea.aibrowser.domain.plugin.PluginCapability
import com.leapsea.aibrowser.domain.plugin.PluginManifest
import com.leapsea.aibrowser.domain.plugin.PluginRegistry
import com.leapsea.aibrowser.domain.plugin.VerifiedPluginPackage
import org.junit.Assert.assertEquals
import org.junit.Test

/** 用户 URL、域名与插件规则进入同一个不可变请求引擎。 */
class PluginNetworkFilterCompilerUserRuleTest {
    private val pluginId = "org.test.adblock"
    // 空资源插件只提供开关身份，确保命中规则确实来自用户快照。
    // 不加载真实插件 JSON，避免用例被内置规则集变化干扰。
    private val registry = PluginRegistry(
        listOf(
            VerifiedPluginPackage(
                PluginManifest(
                    schemaVersion = 1,
                    id = pluginId,
                    version = 1,
                    minEngineVersion = 1,
                    displayName = "Test ad blocker",
                    capabilities = setOf(PluginCapability.NETWORK_FILTER),
                    allowedHosts = setOf("*"),
                    priority = 1,
                    resources = emptyList(),
                ),
                emptyMap(),
            )
        )
    )

    @Test
    fun `compiled user host blocks its HTTPS subresources`() {
        // 用户规则只在网络过滤开关对应的插件已启用时参与编译。
        // 编译时才读取快照，避免引擎运行期访问持久化层。
        val engine = PluginNetworkFilterCompiler {
            listOf(rule("ads.example", UserNetworkFilterRuleScope.HOST, UserNetworkFilterRuleAction.BLOCK))
        }.compile(
            registry = registry,
            enabledPluginIds = setOf(pluginId),
        )

        // 匹配仍经过 NetworkFilterEngine，因此主页放行和 HTTPS 限制不会被绕过。
        // 子域命中证明用户条目使用与内置广告规则相同的 host-suffix 语义。
        assertEquals(
            NetworkFilterDecision.Block("org.leapsea.user-adblock", "user-0"),
            engine.evaluate(
                NetworkFilterRequest(
                    requestUrl = "https://img.ads.example/banner.png",
                    topFrameUrl = "https://news.example/story",
                    method = "GET",
                    mainFrame = false,
                )
            ),
        )
    }

    @Test
    fun `disabled ad blocker does not read or compile user rules`() {
        // 读取计数可以区分“读取后忽略”与“开关处就截止”两种实现。
        var snapshotReads = 0
        val engine = PluginNetworkFilterCompiler {
            snapshotReads++
            listOf(rule("ads.example", UserNetworkFilterRuleScope.HOST, UserNetworkFilterRuleAction.BLOCK))
        }.compile(registry = registry, enabledPluginIds = emptySet())

        // 设置开关关闭后不读取持久化快照，决策必须失败开放。
        assertEquals(0, snapshotReads)
        assertEquals(
            NetworkFilterDecision.Allow,
            engine.evaluate(
                NetworkFilterRequest(
                    requestUrl = "https://ads.example/banner.png",
                    topFrameUrl = "https://news.example/story",
                    method = "GET",
                    mainFrame = false,
                )
            ),
        )
    }

    @Test
    fun `exact URL rule does not block another path and allow exception wins`() {
        // query 是 URL 精确规则的一部分，放行不得扩大到同 host 的其他路径。
        val target = "https://cdn.ads.example/banner.js?slot=1"
        val engine = PluginNetworkFilterCompiler {
            listOf(
                rule("ads.example", UserNetworkFilterRuleScope.HOST, UserNetworkFilterRuleAction.BLOCK),
                rule(target, UserNetworkFilterRuleScope.URL, UserNetworkFilterRuleAction.ALLOW),
            )
        }.compile(registry = registry, enabledPluginIds = setOf(pluginId))

        assertEquals(NetworkFilterDecision.Allow, evaluate(engine, target))
        assertEquals(
            NetworkFilterDecision.Block("org.leapsea.user-adblock", "user-1"),
            evaluate(engine, "https://cdn.ads.example/other.js"),
        )
    }

    private fun evaluate(engine: com.leapsea.aibrowser.domain.adblock.NetworkFilterEngine, url: String) =
        engine.evaluate(NetworkFilterRequest(url, "https://news.example/story", "GET", mainFrame = false))

    private fun rule(
        value: String,
        scope: UserNetworkFilterRuleScope,
        action: UserNetworkFilterRuleAction,
    ) = UserNetworkFilterRule(value, scope, action, enabled = true)
}
