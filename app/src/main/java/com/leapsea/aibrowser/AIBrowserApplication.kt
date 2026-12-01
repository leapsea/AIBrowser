package com.leapsea.aibrowser

import android.app.Application
import android.content.Context
import com.leapsea.aibrowser.core.AppLogger
import com.leapsea.aibrowser.data.localization.AndroidAppLanguageController
import com.leapsea.aibrowser.data.localization.SharedPreferencesAppLanguageSettingsRepository

class AIBrowserApplication : Application() {
    override fun attachBaseContext(base: Context) {
        val language = SharedPreferencesAppLanguageSettingsRepository(base).load()
        super.attachBaseContext(AndroidAppLanguageController.wrap(base, language))
    }

    override fun onCreate() {
        super.onCreate()
        AppLogger.initialize(this)
    }

    val graph: AppGraph by lazy { AppGraph(this) }
}

val android.content.Context.appGraph: AppGraph
    get() = (applicationContext as AIBrowserApplication).graph
