package com.leapsea.aibrowser.data.adblock

import com.leapsea.aibrowser.domain.adblock.AdBlockSubscription
import com.leapsea.aibrowser.domain.adblock.NetworkFilterDecision
import com.leapsea.aibrowser.domain.adblock.NetworkFilterRequest
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRule
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRuleAction
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRuleScope
import com.leapsea.aibrowser.domain.networkrequests.NetworkResourceType
import com.leapsea.aibrowser.domain.plugin.PluginCapability
import com.leapsea.aibrowser.domain.plugin.PluginManifest
import com.leapsea.aibrowser.domain.plugin.PluginRegistry
import com.leapsea.aibrowser.domain.plugin.VerifiedPluginPackage
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 快照提供者：修订号缓存、总开关、启用订阅参与匹配、用户规则优先于订阅。 */
class AdBlockFilterSetProviderTest {
    private val root = Files.createTempDirectory("adblock-provider-test").toFile()
    private val pluginId = "org.test.adblock"
    private val registry = PluginRegistry(
        listOf(
            VerifiedPluginPackage(
                PluginManifest(
                    schemaVersion = 1,
                    id = pluginId,
                    version = 1,
                    minEngineVersion = 1,
                    displayName = "Test",
                    capabilities = setOf(PluginCapability.NETWORK_FILTER),
                    allowedHosts = setOf("*"),
                    priority = 1,
                    resources = emptyList(),
                ),
                emptyMap(),
            ),
        ),
    )
    private var enabled = setOf(pluginId)
    private var userRules = emptyList<UserNetworkFilterRule>()
    private val repository = FileAdBlockSubscriptionRepository(root)
    private val provider = AdBlockFilterSetProvider(
        pluginRegistry = { registry },
        enabledPluginIds = { enabled },
        activeUserRules = { userRules },
        subscriptions = repository,
        networkCompiler = PluginNetworkFilterCompiler { userRules },
        cosmeticCompiler = PluginCosmeticFilterCompiler(),
    )

    @After
    fun clean() {
        // 临时目录只属于本测试。
        root.deleteRecursively()
    }

    private fun request(url: String) = NetworkFilterRequest(url, "https://news.example/story", "GET", false, NetworkResourceType.SCRIPT)

    private fun addList(id: String, rules: String, isEnabled: Boolean = true) {
        val subscription = AdBlockSubscription(id, id, "https://lists.test/$id.txt", enabled = isEnabled)
        repository.add(subscription)
        repository.storeRules(subscription, rules)
    }

    @Test
    fun `enabled subscriptions block and unchanged inputs reuse the snapshot`() {
        addList("on", "||ads.example^\n@@||ads.example/ok.js\n##.ad")
        addList("off", "||off.example^", isEnabled = false)
        val first = provider.current()
        assertSame(first, provider.current())
        assertEquals(
            NetworkFilterDecision.Block("org.leapsea.subscription.on", "||ads.example^"),
            first.evaluate(request("https://cdn.ads.example/x.js")),
        )
        assertEquals(NetworkFilterDecision.Allow, first.evaluate(request("https://ads.example/ok.js")))
        assertEquals(NetworkFilterDecision.Allow, first.evaluate(request("https://off.example/x.js")))
        assertEquals(listOf(".ad"), first.subscriptionSelectors("https://news.example/"))
    }

    @Test
    fun `user allow rule overrides subscription and master switch disables subscriptions`() {
        addList("on", "||ads.example^")
        userRules = listOf(UserNetworkFilterRule("https://ads.example/x.js", UserNetworkFilterRuleScope.URL, UserNetworkFilterRuleAction.ALLOW, true))
        assertEquals(NetworkFilterDecision.Allow, provider.current().evaluate(request("https://ads.example/x.js")))
        userRules = emptyList()
        enabled = emptySet()
        val off = provider.current()
        assertEquals(NetworkFilterDecision.Allow, off.evaluate(request("https://ads.example/x.js")))
        assertTrue(off.subscriptionSelectors("https://news.example/").isEmpty())
    }
}
