package com.leapsea.aibrowser.domain.theme

/** 稳定的用户可见调色板选项；持久化保存 [storageKey]，从不保存序号。 */
enum class ThemePalette(val storageKey: String) {
    INDIGO("indigo"),
    ORANGE("orange"),
    EMERALD("emerald"),
    VIOLET("violet"),
    ROSE("rose"),
    TEAL("teal"),
    ;

    companion object {
        val DEFAULT: ThemePalette = INDIGO

        fun fromStorageKey(value: String?): ThemePalette =
            entries.firstOrNull { it.storageKey == value } ?: DEFAULT
    }
}

/** 供渲染内容（例如内置 HTML 首页）使用的平台无关颜色。 */
data class ThemeColorScheme(
    val primaryCss: String,
    val primaryPressedCss: String,
    val primaryContainerCss: String,
)

interface ThemePaletteCatalog {
    fun colors(palette: ThemePalette): ThemeColorScheme
}

interface ThemeSettingsRepository {
    fun load(): ThemePalette
    fun save(palette: ThemePalette)
}
