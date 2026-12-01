package com.leapsea.aibrowser.ui.theme

import android.content.Context
import android.os.Bundle
import android.util.TypedValue
import androidx.activity.ComponentActivity
import com.leapsea.aibrowser.appGraph
import com.leapsea.aibrowser.data.localization.AndroidAppLanguageController
import com.leapsea.aibrowser.data.localization.SharedPreferencesAppLanguageSettingsRepository
import com.leapsea.aibrowser.domain.localization.AppLanguage
import com.leapsea.aibrowser.domain.theme.ThemePalette

/**
 * 应用持久化的主题与语言，并在设置变化后重建当前 Activity。
 * 依赖统一取自 AppGraph；只有 attachBaseContext 发生在 Application 对象图可用之前，才直接构造仓储。
 */
abstract class ThemedActivity : ComponentActivity() {
    private lateinit var appliedPalette: ThemePalette
    private lateinit var appliedLanguage: AppLanguage

    override fun attachBaseContext(newBase: Context) {
        // 此时 applicationContext 尚未与 Activity 绑定，appGraph 不可用，只能读取同一份偏好文件。
        val language = SharedPreferencesAppLanguageSettingsRepository(newBase).load()
        super.attachBaseContext(AndroidAppLanguageController.wrap(newBase, language))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // 记录本实例实际应用的主题与语言，onStart 时与最新设置比较。
        appliedPalette = appGraph.themeSettingsRepository.load()
        appliedLanguage = appGraph.appLanguageSettingsRepository.load()
        setTheme(appGraph.themePaletteCatalog.themeStyle(appliedPalette))
        super.onCreate(savedInstanceState)
    }

    override fun onStart() {
        super.onStart()
        // 从设置页返回时可能已切换主题或语言，任一变化都需要重建才能重新加载资源。
        val paletteChanged = appGraph.themeSettingsRepository.load() != appliedPalette
        val languageChanged = appGraph.appLanguageSettingsRepository.load() != appliedLanguage
        if (paletteChanged || languageChanged) recreate()
    }

    protected fun themeColor(attribute: Int): Int {
        val value = TypedValue()
        check(theme.resolveAttribute(attribute, value, true)) {
            "Theme color attribute is missing: $attribute"
        }
        return value.data
    }
}
