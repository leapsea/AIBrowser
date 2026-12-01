package com.leapsea.aibrowser.data.backup

import com.leapsea.aibrowser.domain.backup.BrowserCoreBackupRepository
import com.leapsea.aibrowser.domain.backup.BrowserDataBackup
import com.leapsea.aibrowser.domain.backup.BrowserDataBackupPolicy
import com.leapsea.aibrowser.domain.backup.CookieBackup
import com.leapsea.aibrowser.domain.moretoolbar.MoreToolbarCatalogProvider
import com.leapsea.aibrowser.domain.plugin.PluginRegistry
import com.leapsea.aibrowser.domain.translation.TranslationLanguageCatalog
import java.util.UUID

/**
 * 应用层协调器分离“主线程读写 WebView Cookie”与“I/O 线程读写业务数据”。
 * 解析与全量校验完成前绝不写入；覆盖失败时尽力回滚快照和当前安装的 SAF 目录。
 */
class BrowserDataBackupCoordinator(
    private val coreRepository: BrowserCoreBackupRepository,
    private val settingsStore: BrowserSettingsBackupStore,
    private val moreToolbarCatalog: MoreToolbarCatalogProvider,
    private val pluginRegistry: PluginRegistry,
    private val translationLanguageCatalog: TranslationLanguageCatalog,
) {
    data class ExportDocument(val json: String, val backup: BrowserDataBackup)
    private data class PendingRestore(val token: String, val backup: BrowserDataBackup)

    private var pendingRestore: PendingRestore? = null

    fun exportDocument(cookies: CookieBackup): ExportDocument {
        val backup = BrowserDataBackup(
            exportedAtEpochMs = System.currentTimeMillis(),
            core = coreRepository.snapshot(),
            settings = settingsStore.snapshot(),
            cookies = cookies,
        )
        val validated = validate(backup)
        return ExportDocument(BrowserDataBackupJsonCodec.encode(validated), validated)
    }

    fun parseAndValidate(json: String): BrowserDataBackup {
        require(json.toByteArray(Charsets.UTF_8).size <= BrowserDataBackupPolicy.MAX_JSON_BYTES) {
            "BACKUP_JSON_TOO_LARGE"
        }
        return validate(BrowserDataBackupJsonCodec.decode(json))
    }

    /**
     * 快照只在 Settings -> Browser 的 Activity Result 窗口内存活，Intent 只传随机令牌。
     * 进程死亡会丢弃尚未写入的快照，不用临时文件保存 Cookie 或本地地址。
     */
    @Synchronized
    fun stageRestore(backup: BrowserDataBackup): String {
        val token = UUID.randomUUID().toString()
        pendingRestore = PendingRestore(token, validate(backup))
        return token
    }

    @Synchronized
    fun consumeStagedRestore(token: String): BrowserDataBackup? {
        val pending = pendingRestore?.takeIf { it.token == token } ?: return null
        pendingRestore = null
        return pending.backup
    }

    fun restoreCoreAndSettings(backup: BrowserDataBackup) {
        val validated = validate(backup)
        // 本机补偿包含图标引用，不能复用已剔除本地路径的导出模型。
        val previousCore = coreRepository.captureRollback()
        val previousSettings = settingsStore.rollbackState()
        try {
            coreRepository.replace(validated.core)
            settingsStore.replace(validated.settings)
        } catch (error: Exception) {
            // 回滚不覆盖原异常，但会尽力把两个持久化域恢复到导入前。
            // 补偿失败附加到原异常，操作层据此明确报告可能存在跨存储域中断。
            runCatching { coreRepository.restoreRollback(previousCore) }.onFailure(error::addSuppressed)
            runCatching { settingsStore.restoreRollback(previousSettings) }.onFailure(error::addSuppressed)
            throw error
        }
    }

    private fun validate(backup: BrowserDataBackup): BrowserDataBackup {
        val toolbarCatalog = moreToolbarCatalog.load()
        val pluginIds = pluginRegistry.all().mapTo(linkedSetOf()) { it.manifest.id }
        val languageTags = translationLanguageCatalog.supportedLanguageTags().toSet()
        return BrowserDataBackupPolicy.validate(backup, toolbarCatalog, pluginIds, languageTags)
    }
}
