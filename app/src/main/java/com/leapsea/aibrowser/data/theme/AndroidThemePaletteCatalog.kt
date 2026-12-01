package com.leapsea.aibrowser.data.theme

import android.content.Context
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.domain.theme.ThemeColorScheme
import com.leapsea.aibrowser.domain.theme.ThemePalette
import com.leapsea.aibrowser.domain.theme.ThemePaletteCatalog
import java.util.Locale

/** 每个受支持主色调色板唯一的 Android 资源映射。 */
class AndroidThemePaletteCatalog(private val context: Context) : ThemePaletteCatalog {
    override fun colors(palette: ThemePalette): ThemeColorScheme {
        val resources = resources(palette)
        return ThemeColorScheme(
            primaryCss = context.getColor(resources.primaryColor).toCssColor(),
            primaryPressedCss = context.getColor(resources.primaryPressedColor).toCssColor(),
            primaryContainerCss = context.getColor(resources.primaryContainerColor).toCssColor(),
        )
    }

    fun themeStyle(palette: ThemePalette): Int = resources(palette).themeStyle

    fun primaryColor(palette: ThemePalette): Int = context.getColor(resources(palette).primaryColor)

    fun primaryContainerColor(palette: ThemePalette): Int =
        context.getColor(resources(palette).primaryContainerColor)

    private fun resources(palette: ThemePalette): PaletteResources = when (palette) {
        ThemePalette.INDIGO -> PaletteResources(
            R.style.Theme_AIBrowser_Indigo,
            R.color.palette_indigo_primary,
            R.color.palette_indigo_pressed,
            R.color.palette_indigo_container,
        )
        ThemePalette.ORANGE -> PaletteResources(
            R.style.Theme_AIBrowser_Orange,
            R.color.palette_orange_primary,
            R.color.palette_orange_pressed,
            R.color.palette_orange_container,
        )
        ThemePalette.EMERALD -> PaletteResources(
            R.style.Theme_AIBrowser_Emerald,
            R.color.palette_emerald_primary,
            R.color.palette_emerald_pressed,
            R.color.palette_emerald_container,
        )
        ThemePalette.VIOLET -> PaletteResources(
            R.style.Theme_AIBrowser_Violet,
            R.color.palette_violet_primary,
            R.color.palette_violet_pressed,
            R.color.palette_violet_container,
        )
        ThemePalette.ROSE -> PaletteResources(
            R.style.Theme_AIBrowser_Rose,
            R.color.palette_rose_primary,
            R.color.palette_rose_pressed,
            R.color.palette_rose_container,
        )
        ThemePalette.TEAL -> PaletteResources(
            R.style.Theme_AIBrowser_Teal,
            R.color.palette_teal_primary,
            R.color.palette_teal_pressed,
            R.color.palette_teal_container,
        )
    }

    private fun Int.toCssColor(): String =
        String.format(Locale.ROOT, "#%06X", this and 0x00FFFFFF)

    private data class PaletteResources(
        val themeStyle: Int,
        val primaryColor: Int,
        val primaryPressedColor: Int,
        val primaryContainerColor: Int,
    )
}
