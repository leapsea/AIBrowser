package com.leapsea.aibrowser.data.moretoolbar

import android.annotation.SuppressLint
import android.content.Context
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.domain.moretoolbar.MoreToolbarCatalog
import com.leapsea.aibrowser.domain.moretoolbar.MoreToolbarCatalogProvider
import com.leapsea.aibrowser.domain.moretoolbar.MoreToolbarToolDefinition
import com.leapsea.aibrowser.domain.moretoolbar.MoreToolbarToolKind
import org.json.JSONObject

/** 从 res/raw 读取应用内置的工具目录；该文件是默认顺序和可见性的唯一事实源。 */
class RawResourceMoreToolbarCatalogProvider(private val context: Context) : MoreToolbarCatalogProvider {
    override fun load(): MoreToolbarCatalog {
        val root = context.resources.openRawResource(R.raw.more_toolbar_catalog)
            .bufferedReader().use { JSONObject(it.readText()) }
        val toolsJson = root.getJSONArray("tools")
        val tools = buildList {
            repeat(toolsJson.length()) { index ->
                val item = toolsJson.getJSONObject(index)
                add(
                    MoreToolbarToolDefinition(
                        id = item.getString("id"),
                        viewIdResourceName = item.getString("viewIdResource"),
                        labelResourceName = item.getString("labelResource"),
                        iconResourceName = item.getString("iconResource"),
                        kind = MoreToolbarToolKind.valueOf(item.getString("kind").uppercase()),
                        enabledByDefault = item.optBoolean("enabledByDefault", true),
                        required = item.optBoolean("required", false),
                    ),
                )
            }
        }
        return MoreToolbarCatalog(
            schemaVersion = root.getInt("schemaVersion"),
            columns = root.optInt("columns", 5),
            tools = tools,
        ).also { catalog ->
            require(catalog.tools.size <= MAX_TOOL_COUNT) { "Toolbar catalog exceeds two 5x2 pages" }
            catalog.tools.forEach { tool ->
                require(resourceId(tool.labelResourceName, "string") != 0) { "Unknown label: ${tool.labelResourceName}" }
                require(resourceId(tool.iconResourceName, "drawable") != 0) { "Unknown icon: ${tool.iconResourceName}" }
                require(resourceId(tool.viewIdResourceName, "id") != 0) { "Unknown view id: ${tool.viewIdResourceName}" }
            }
        }
    }

    @SuppressLint("DiscouragedApi") // 资源名就是 raw JSON 目录的稳定外部键，并有 keep 规则保护。
    private fun resourceId(name: String, type: String): Int =
        context.resources.getIdentifier(name, type, context.packageName)

    private companion object {
        const val MAX_TOOL_COUNT = 20
    }
}
