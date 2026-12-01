package com.leapsea.aibrowser.data.plugin

import com.leapsea.aibrowser.data.adblock.PluginNetworkFilterCompiler
import com.leapsea.aibrowser.data.adblock.PluginCosmeticFilterCompiler
import com.leapsea.aibrowser.domain.adblock.NetworkFilterDecision
import com.leapsea.aibrowser.domain.adblock.NetworkFilterRequest
import com.leapsea.aibrowser.domain.plugin.PluginRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class BuiltInPluginCatalogTest {
    @Test
    fun `bundled catalog hashes and rule schemas compile`() {
        val assets = assetsDirectory()
        val packages = PluginCatalogJsonCodec.decode(
            File(assets, PluginCatalogJsonCodec.DEFAULT_INDEX_PATH).readText(),
        ) { path -> File(assets, path).readBytes() }
        val packageValue = packages.single()
        val engine = PluginNetworkFilterCompiler().compile(
            PluginRegistry(packages),
            setOf(packageValue.manifest.id),
        )

        assertFalse(engine.isEmpty())
        assertEquals(
            NetworkFilterDecision.Block(packageValue.manifest.id, "doubleclick"),
            engine.evaluate(
                NetworkFilterRequest(
                    requestUrl = "https://securepubads.g.doubleclick.net/tag.js",
                    topFrameUrl = "https://example.com/article",
                    method = "GET",
                    mainFrame = false,
                )
            ),
        )
        val cosmeticEngine = PluginCosmeticFilterCompiler().compile(
            PluginRegistry(packages),
            setOf(packageValue.manifest.id),
        )
        assertEquals(
            listOf(".promotion-mobile-ads", ".promotion-nested-ad", ".promotion-feed-item"),
            cosmeticEngine.stylesFor("https://www.nodeloc.com/t/topic/103904").single().selectors,
        )
        assertEquals(emptyList<Any>(), cosmeticEngine.stylesFor("https://nodeloc.com.example/topic"))
    }

    private fun assetsDirectory(): File {
        val fromModule = File("src/main/assets")
        val fromRepository = File("app/src/main/assets")
        return when {
            fromModule.isDirectory -> fromModule
            fromRepository.isDirectory -> fromRepository
            else -> error("Could not find main assets from ${File(".").absolutePath}")
        }
    }
}
