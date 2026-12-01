package com.leapsea.aibrowser.data.backup

import android.annotation.SuppressLint
import android.os.Looper
import android.webkit.CookieManager
import androidx.webkit.CookieManagerCompat
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature
import com.leapsea.aibrowser.data.tabs.AndroidWebViewProfileManager
import com.leapsea.aibrowser.domain.backup.BrowserDataBackupPolicy
import com.leapsea.aibrowser.domain.backup.CookieBackup
import com.leapsea.aibrowser.domain.backup.CookieBackupBoundary
import com.leapsea.aibrowser.domain.backup.CookieBackupEntry
import com.leapsea.aibrowser.domain.backup.CookieBackupStatus
import com.leapsea.aibrowser.domain.backup.CookieProfileMode
import com.leapsea.aibrowser.domain.tabs.BrowserTabGroupRecord
import com.leapsea.aibrowser.domain.tabs.BrowserTabRecord
import java.net.URI

data class CookieRestoreResult(
    val restoredEntries: Int,
    val failedEntries: Int,
    val skippedReason: String? = null,
)

/**
 * WebView 没有“枚举全部 Cookie 来源”接口，因此只备份当前打开 Tab URL 可见的 Cookie。
 * GET_COOKIE_INFO 能力保留 Domain/Path/Expires/Secure/HttpOnly 等属性；缺失时不使用普通 getCookie 降级。
 */
class WebViewCookieBackupGateway {
    @SuppressLint("RequiresFeature") // currentProfileMode 已将可选 WebView 能力收敛为可穷举分支。
    fun capture(groups: List<BrowserTabGroupRecord>, tabs: List<BrowserTabRecord>): CookieBackup {
        requireMainThread()
        // 能力快照与本次读取绑定，不根据品牌或 Android API 版本猜测实现。
        val mode = currentProfileMode()
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.GET_COOKIE_INFO)) {
            return CookieBackup(CookieBackupStatus.UNSUPPORTED, mode, REASON_COOKIE_INFO_UNSUPPORTED, emptyList())
        }
        var readFailed = false
        val boundaries = when (mode) {
            CookieProfileMode.GROUPED -> groups.sortedBy(BrowserTabGroupRecord::position).map { group ->
                // 每个 group 只查询自身 Tab URL，不在 Profile 之间复制或合并 Cookie。
                val manager = ProfileStore.getInstance()
                    .getProfile(AndroidWebViewProfileManager.profileName(group.id))
                    ?.cookieManager
                if (manager == null) {
                    // 未创建过的 Profile 不会有 Cookie，不为导出而产生新 Profile。
                    CookieBackupBoundary(group.id, emptyList())
                } else {
                    val urls = tabs.filter { it.groupId == group.id }.map(BrowserTabRecord::url)
                    val result = captureBoundary(group.id, manager, urls)
                    readFailed = readFailed || result.failed
                    result.boundary
                }
            }
            CookieProfileMode.SHARED -> {
                // 不支持多 Profile 时只产生一个 shared 边界，与实际隔离能力一致。
                val result = captureBoundary(
                    BrowserDataBackupPolicy.SHARED_COOKIE_BOUNDARY,
                    CookieManager.getInstance(),
                    tabs.map(BrowserTabRecord::url),
                )
                readFailed = result.failed
                listOf(result.boundary)
            }
        }
        val totalEntries = boundaries.sumOf { it.entries.size }
        // 超限时不截断后冒充完整备份，整个 Cookie 部分明确标为 PARTIAL。
        if (totalEntries > BrowserDataBackupPolicy.MAX_COOKIE_ENTRIES) {
            return CookieBackup(CookieBackupStatus.PARTIAL, mode, REASON_COOKIE_LIMIT, emptyList())
        }
        return CookieBackup(
            status = if (readFailed) CookieBackupStatus.PARTIAL else CookieBackupStatus.COMPLETE,
            profileMode = mode,
            reason = REASON_COOKIE_READ_FAILED.takeIf { readFailed },
            boundaries = boundaries,
        )
    }

    /**
     * 只有完整备份且 Profile 模式一致时才先清理后恢复。
     * 部分快照如果覆盖现有 Cookie 会导致不可预期的登录丢失，因此必须跳过。
     */
    @SuppressLint("RequiresFeature") // GROUPED 分支只能由 MULTI_PROFILE 能力检查产生。
    fun restore(cookies: CookieBackup, onComplete: (CookieRestoreResult) -> Unit) {
        requireMainThread()
        val currentMode = currentProfileMode()
        when {
            cookies.status != CookieBackupStatus.COMPLETE -> {
                onComplete(CookieRestoreResult(0, 0, REASON_SOURCE_INCOMPLETE))
                return
            }
            cookies.profileMode != currentMode -> {
                onComplete(CookieRestoreResult(0, 0, REASON_PROFILE_MODE_MISMATCH))
                return
            }
        }
        val targets = cookies.boundaries.map { boundary ->
            // 仅在通过模式校验后创建缺失 Profile，使导入的 group 可承载自身 Cookie。
            val manager = when (currentMode) {
                CookieProfileMode.GROUPED -> ProfileStore.getInstance()
                    .getOrCreateProfile(AndroidWebViewProfileManager.profileName(boundary.key))
                    .cookieManager
                CookieProfileMode.SHARED -> CookieManager.getInstance()
            }
            manager to boundary.entries
        }
        restoreBoundary(targets, 0, 0, 0, onComplete)
    }

    fun currentProfileMode(): CookieProfileMode = if (
        // 实际能力决定备份边界，不能用系统版本或设备型号代替运行时探测。
        WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
    ) CookieProfileMode.GROUPED else CookieProfileMode.SHARED

    @SuppressLint("RequiresFeature") // 调用者已在入口处确认 GET_COOKIE_INFO，本方法不单独对外。
    private fun captureBoundary(key: String, manager: CookieManager, urls: List<String>): CapturedBoundary {
        var failed = false
        val entries = linkedMapOf<String, CookieBackupEntry>()
        urls.asSequence().filter(::isHttpUrl).distinct().forEach { url ->
            // 同一 Cookie 可能对多个打开 URL 可见，去重键仍保留具体查询 URL。
            runCatching { CookieManagerCompat.getCookieInfo(manager, url) }
                .onSuccess { values ->
                    values.forEach { setCookie ->
                        if (setCookie.isNotBlank() && setCookie.length <= BrowserDataBackupPolicy.MAX_COOKIE_LENGTH) {
                            entries.putIfAbsent("$url\u0000$setCookie", CookieBackupEntry(url, setCookie))
                        } else {
                            failed = true
                        }
                    }
                }
                .onFailure { failed = true }
        }
        return CapturedBoundary(CookieBackupBoundary(key, entries.values.toList()), failed)
    }

    private fun restoreBoundary(
        targets: List<Pair<CookieManager, List<CookieBackupEntry>>>,
        targetIndex: Int,
        restored: Int,
        failed: Int,
        onComplete: (CookieRestoreResult) -> Unit,
    ) {
        if (targetIndex >= targets.size) {
            onComplete(CookieRestoreResult(restored, failed))
            return
        }
        val (manager, entries) = targets[targetIndex]
        // 每个实际 CookieManager 串行执行清理和回写，不在 flush 前切换下一边界。
        manager.removeAllCookies {
            restoreEntry(manager, entries, 0, restored, failed) { nextRestored, nextFailed ->
                manager.flush()
                restoreBoundary(targets, targetIndex + 1, nextRestored, nextFailed, onComplete)
            }
        }
    }

    private fun restoreEntry(
        manager: CookieManager,
        entries: List<CookieBackupEntry>,
        index: Int,
        restored: Int,
        failed: Int,
        onComplete: (Int, Int) -> Unit,
    ) {
        if (index >= entries.size) {
            onComplete(restored, failed)
            return
        }
        val entry = entries[index]
        // setCookie 的异步结果逐条计数，任何 false 都不会被报告为完整成功。
        manager.setCookie(entry.url, entry.setCookie) { success ->
            restoreEntry(
                manager,
                entries,
                index + 1,
                restored + if (success) 1 else 0,
                failed + if (success) 0 else 1,
                onComplete,
            )
        }
    }

    private fun requireMainThread() {
        // ProfileStore 的线程约束在端口处立即检查，避免错误调度演变为厂商差异。
        check(Looper.myLooper() == Looper.getMainLooper()) { "COOKIE_BACKUP_REQUIRES_MAIN_THREAD" }
    }

    private fun isHttpUrl(value: String): Boolean = runCatching { URI(value) }.getOrNull()?.let { uri ->
        uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank()
    } == true

    private data class CapturedBoundary(val boundary: CookieBackupBoundary, val failed: Boolean)

    companion object {
        const val REASON_COOKIE_INFO_UNSUPPORTED = "GET_COOKIE_INFO_UNSUPPORTED"
        const val REASON_COOKIE_READ_FAILED = "COOKIE_READ_FAILED"
        const val REASON_COOKIE_LIMIT = "COOKIE_LIMIT_EXCEEDED"
        const val REASON_SOURCE_INCOMPLETE = "SOURCE_COOKIE_BACKUP_INCOMPLETE"
        const val REASON_PROFILE_MODE_MISMATCH = "COOKIE_PROFILE_MODE_MISMATCH"
    }
}
