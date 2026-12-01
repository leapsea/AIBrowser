package com.leapsea.aibrowser.ui.settings

import androidx.lifecycle.ViewModel

/**
 * 设置分类页的跨重建状态。业务设置值仍以各领域 Repository 为事实来源，这里只记录页面级的一次性动作，
 * 避免旋转或语言切换重建后重复执行。
 */
internal class SettingsSectionViewModel : ViewModel() {
    // 翻译分类的 SDK 模型清单每次进入页面只主动刷新一次。
    var translationModelsRefreshed: Boolean = false
        private set

    /** 返回 true 表示本次需要刷新，同时把状态标记为已刷新。 */
    fun consumeTranslationRefresh(): Boolean {
        if (translationModelsRefreshed) return false
        translationModelsRefreshed = true
        return true
    }
}
