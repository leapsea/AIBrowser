package com.leapsea.aibrowser.data.backup

import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRuleRepository
import com.leapsea.aibrowser.domain.backup.BrowserSettingsBackup
import com.leapsea.aibrowser.domain.backup.PortableDownloadSettings
import com.leapsea.aibrowser.domain.bookmarks.HomePageSettingsRepository
import com.leapsea.aibrowser.domain.bottomsheet.BottomSheetPresentationSettingsRepository
import com.leapsea.aibrowser.domain.checkin.SiteCheckInUiSettings
import com.leapsea.aibrowser.domain.checkin.SiteCheckInUiSettingsRepository
import com.leapsea.aibrowser.domain.download.DownloadSettings
import com.leapsea.aibrowser.domain.download.DownloadSettingsRepository
import com.leapsea.aibrowser.domain.localization.AppLanguageSettingsRepository
import com.leapsea.aibrowser.domain.miniwindow.MiniWindowSettingsRepository
import com.leapsea.aibrowser.domain.moretoolbar.MoreToolbarCatalogProvider
import com.leapsea.aibrowser.domain.moretoolbar.MoreToolbarConfigurationRepository
import com.leapsea.aibrowser.domain.plugin.PluginEnablementRepository
import com.leapsea.aibrowser.domain.search.SearchEngineSelectionRepository
import com.leapsea.aibrowser.domain.tabs.TabMoveWarningSettingsRepository
import com.leapsea.aibrowser.domain.tabs.TabWebViewPoolSettingsRepository
import com.leapsea.aibrowser.domain.theme.ThemeSettingsRepository
import com.leapsea.aibrowser.domain.translation.TranslationSettingsRepository
import com.leapsea.aibrowser.domain.useragent.UserAgentSettingsRepository
import com.leapsea.aibrowser.domain.search.SearchResultLinkSettingsRepository
import com.leapsea.aibrowser.domain.webdisplay.WebDisplaySettingsRepository

/**
 * 设置备份只通过各领域 Repository 读写，不直接扫描 SharedPreferences 文件。
 * 这个白名单边界是“不导出权限或易变地址”的核心保障。
 */
class BrowserSettingsBackupStore(
    private val appLanguage: AppLanguageSettingsRepository,
    private val theme: ThemeSettingsRepository,
    private val homePage: HomePageSettingsRepository,
    private val searchSelection: SearchEngineSelectionRepository,
    private val userAgent: UserAgentSettingsRepository,
    private val webDisplay: WebDisplaySettingsRepository,
    private val download: DownloadSettingsRepository,
    private val moreToolbarCatalog: MoreToolbarCatalogProvider,
    private val moreToolbar: MoreToolbarConfigurationRepository,
    private val pluginEnablement: PluginEnablementRepository,
    private val userNetworkRules: UserNetworkFilterRuleRepository,
    private val translation: TranslationSettingsRepository,
    private val tabMoveWarning: TabMoveWarningSettingsRepository,
    private val tabWebViewPool: TabWebViewPoolSettingsRepository,
    private val bottomSheet: BottomSheetPresentationSettingsRepository,
    private val miniWindow: MiniWindowSettingsRepository,
    private val siteCheckInUi: SiteCheckInUiSettingsRepository,
    private val searchResultLinks: SearchResultLinkSettingsRepository,
) {
    data class RollbackState(
        val portable: BrowserSettingsBackup,
        /** 回滚只在当前安装内使用，该 URI 永远不会进入 JSON。 */
        val currentDownloadSettings: DownloadSettings,
        /** 签到结果不进入 JSON，仅为本次失败回滚短暂保留。 */
        val currentSiteCheckInUiSettings: SiteCheckInUiSettings,
    )

    fun snapshot(): BrowserSettingsBackup {
        val downloadSettings = download.load()
        return BrowserSettingsBackup(
            appLanguage = appLanguage.load(),
            themePalette = theme.load(),
            homePage = homePage.load(),
            selectedSearchEngineId = searchSelection.loadSelectedId(),
            userAgent = userAgent.load(),
            webDisplay = webDisplay.load(),
            // destinationTreeUri 不进入可移植模型，后续扩展字段也需通过这里明确选择。
            download = PortableDownloadSettings(
                parallelConnections = downloadSettings.parallelConnections,
                maxConcurrentDownloads = downloadSettings.maxConcurrentDownloads,
                wifiOnly = downloadSettings.wifiOnly,
                overwriteExisting = downloadSettings.overwriteExisting,
                activeSortOrder = downloadSettings.activeSortOrder,
            ),
            moreToolbar = moreToolbar.load(moreToolbarCatalog.load()),
            enabledPluginIds = pluginEnablement.enabledPluginIds(),
            userNetworkFilterRules = userNetworkRules.rules(),
            translation = translation.load(),
            showTabMoveWarning = tabMoveWarning.shouldShowWarning(),
            tabWebViewPool = tabWebViewPool.load(),
            bottomSheet = bottomSheet.load(),
            miniWindow = miniWindow.load(),
            searchResultLinks = searchResultLinks.load(),
        )
    }

    fun replace(settings: BrowserSettingsBackup) {
        // 各 Repository 仍是自身值的最终校验边界，Store 不绕过它们直写偏好文件。
        appLanguage.save(settings.appLanguage)
        theme.save(settings.themePalette)
        homePage.save(settings.homePage)
        if (settings.selectedSearchEngineId == null) searchSelection.clearSelectedId()
        else searchSelection.saveSelectedId(settings.selectedSearchEngineId)
        userAgent.save(settings.userAgent)
        webDisplay.save(settings.webDisplay)
        // 不仅忽略备份中的地址，而是主动清空当前安装的旧 SAF 授权引用。
        download.save(
            DownloadSettings(
                parallelConnections = settings.download.parallelConnections,
                maxConcurrentDownloads = settings.download.maxConcurrentDownloads,
                wifiOnly = settings.download.wifiOnly,
                overwriteExisting = settings.download.overwriteExisting,
                destinationTreeUri = null,
                activeSortOrder = settings.download.activeSortOrder,
            )
        )
        moreToolbar.save(settings.moreToolbar)
        pluginEnablement.replaceEnabledPluginIds(settings.enabledPluginIds)
        userNetworkRules.replaceAll(settings.userNetworkFilterRules)
        translation.save(settings.translation)
        if (settings.showTabMoveWarning) tabMoveWarning.restoreWarnings() else tabMoveWarning.suppressFutureWarnings()
        tabWebViewPool.save(settings.tabWebViewPool)
        bottomSheet.save(settings.bottomSheet)
        miniWindow.save(settings.miniWindow)
        searchResultLinks.save(settings.searchResultLinks)
        // 旧签到结果引用的 group 可能已被覆盖；它是历史展示而非可移植设置。
        siteCheckInUi.save(SiteCheckInUiSettings())
    }

    fun rollbackState(): RollbackState = RollbackState(snapshot(), download.load(), siteCheckInUi.load())

    fun restoreRollback(state: RollbackState) {
        // 回滚沿用正常写入边界，避免出现只为恢复而绕过校验的第二套路径。
        replace(state.portable)
        // replace 出于可移植要求清空目录，同安装失败回滚必须再精确还原原 URI。
        download.save(state.currentDownloadSettings)
        siteCheckInUi.save(state.currentSiteCheckInUiSettings)
    }
}
