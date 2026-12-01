package com.leapsea.aibrowser.data.plugin

import android.content.Context
import com.leapsea.aibrowser.core.AppError
import com.leapsea.aibrowser.domain.plugin.PluginCatalogProvider
import com.leapsea.aibrowser.domain.plugin.VerifiedPluginPackage

/** 随 APK 内置的最后已知可用插件源；不访问网络，也不加载可执行代码。 */
class AssetPluginCatalogProvider(
    context: Context,
    private val indexPath: String = PluginCatalogJsonCodec.DEFAULT_INDEX_PATH,
) : PluginCatalogProvider {
    private val assets = context.applicationContext.assets

    override fun load(): List<VerifiedPluginPackage> {
        val index = runCatching { assets.open(indexPath).bufferedReader().use { it.readText() } }
            .getOrElse { throw AppError.InvalidInput("无法加载内置插件目录") }
        return PluginCatalogJsonCodec.decode(index) { path ->
            assets.open(path).use { input -> input.readBytes() }
        }
    }
}
