package com.leapsea.aibrowser.core

import android.Manifest
import android.app.NotificationManager
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.webkit.WebView
import androidx.core.content.FileProvider
import com.leapsea.aibrowser.BuildConfig
import com.leapsea.aibrowser.R
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 在缓存目录生成刻意精简、不含敏感信息的支持诊断包。 */
class DiagnosticLogExporter(context: Context) {
    private val appContext = context.applicationContext

    fun export(): File {
        val exportDirectory = File(appContext.cacheDir, EXPORT_DIRECTORY)
        check(exportDirectory.exists() || exportDirectory.mkdirs()) {
            "Unable to create diagnostics export directory"
        }
        val archive = File(exportDirectory, "diagnostics-${System.currentTimeMillis()}.zip")
        ZipOutputStream(archive.outputStream().buffered()).use { zip ->
            zip.putText(REPORT_FILE_NAME, buildReport())
            AppLogger.snapshotDiagnosticLogs().forEach { log ->
                zip.putNextEntry(ZipEntry("logs/${log.name}"))
                // 纵深防御：即使旧版本遗留了未脱敏的日志行，导出包依然安全。
                zip.write(sanitizeLogFile(log.content))
                zip.closeEntry()
            }
        }
        trimOldArchives(exportDirectory)
        return archive
    }

    /** 调用方提供 Activity Context，使分享无需新建任务栈。 */
    fun share(activityContext: Context, archive: File) {
        val uri = FileProvider.getUriForFile(appContext, FILE_PROVIDER_AUTHORITY, archive)
        val sendIntent = Intent(Intent.ACTION_SEND)
            .setType("application/zip")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        sendIntent.clipData = ClipData.newRawUri("diagnostic-log", uri)
        activityContext.startActivity(
            Intent.createChooser(sendIntent, activityContext.getString(R.string.diagnostic_logs_share_chooser_title))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
        )
    }

    private fun buildReport(): String = buildString {
        appendLine("AI Browser diagnostic report")
        appendLine("applicationId=${BuildConfig.APPLICATION_ID}")
        appendLine("version=${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        appendLine("androidApi=${Build.VERSION.SDK_INT}")
        appendLine("device=${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("systemWebView=${systemWebViewVersion()}")
        appendLine("notifications=${notificationStatus()}")
        appendLine("privacy=No Android ID, IP address, cookie, database, or web page content is included.")
    }

    private fun systemWebViewVersion(): String = runCatching {
        WebView.getCurrentWebViewPackage()?.versionName ?: "unavailable"
    }.getOrDefault("unavailable")

    private fun notificationStatus(): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            appContext.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return "permission-denied"
        val manager = appContext.getSystemService(NotificationManager::class.java)
        return if (manager?.areNotificationsEnabled() == false) "disabled" else "enabled"
    }

    private fun ZipOutputStream.putText(name: String, text: String) {
        putNextEntry(ZipEntry(name))
        write(text.toByteArray(Charsets.UTF_8))
        closeEntry()
    }

    private fun sanitizeLogFile(content: ByteArray): ByteArray = content
        .toString(Charsets.UTF_8)
        .lineSequence()
        .joinToString(separator = "\n") { line -> DiagnosticLogSanitizer.sanitize(line) }
        .toByteArray(Charsets.UTF_8)

    private fun trimOldArchives(directory: File) {
        runCatching {
            directory.listFiles()
                .orEmpty()
                .filter { file -> file.isFile && file.name.startsWith("diagnostics-") && file.extension == "zip" }
                .sortedByDescending(File::lastModified)
                .drop(MAX_ARCHIVE_COUNT)
                .forEach(File::delete)
        }
    }

    private companion object {
        const val EXPORT_DIRECTORY = "diagnostics"
        const val REPORT_FILE_NAME = "diagnostic_report.txt"
        const val FILE_PROVIDER_AUTHORITY = "${BuildConfig.APPLICATION_ID}.diagnostics.fileprovider"
        const val MAX_ARCHIVE_COUNT = 3
    }
}
