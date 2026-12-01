package com.leapsea.aibrowser.core

import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class DiagnosticLogFile(val name: String, val content: ByteArray)

/**
 * 有界的应用私有诊断日志存储。
 *
 * 应用运行在默认、`:web`、`:translation` 多个进程中，而进程内锁无法跨进程互斥，
 * 因此每个进程只写入自己的文件组（`app.log`、`app-web.log` …），轮转互不干扰；
 * 导出时 [snapshot] 汇总目录下所有进程的文件。
 */
class RollingDiagnosticLogStore(filesDir: File, processTag: String = "") {
    private val directory = File(filesDir, DIRECTORY_NAME)
    private val lock = Any()
    // 主进程沿用旧文件名，升级后已有日志仍可导出。
    private val baseFileName = if (processTag.isBlank()) BASE_FILE_NAME else "app-${sanitizeTag(processTag)}.log"

    fun append(level: String, message: String) {
        synchronized(lock) {
            // SimpleDateFormat 是可变对象，格式化必须与文件 I/O 处于同一把锁内。
            val entry = "${timestampFormat.format(Date())} $level $message\n"
                .toByteArray(StandardCharsets.UTF_8)
            runCatching {
                if (!directory.exists() && !directory.mkdirs()) return
                val active = activeFile()
                if (active.length() + entry.size > MAX_FILE_BYTES && !rotate()) return
                FileOutputStream(activeFile(), true).buffered().use { output -> output.write(entry) }
            }
        }
    }

    /**
     * 本进程文件在锁内读取，保证不会读到轮转一半的状态；其他进程的文件尽力读取，
     * 最坏情况只是最后一行不完整，不影响导出。
     */
    fun snapshot(): List<DiagnosticLogFile> = synchronized(lock) {
        runCatching {
            directory.listFiles().orEmpty()
                .filter { it.isFile && LOG_FILE_PATTERN.matches(it.name) }
                .sortedBy { it.name }
                .mapNotNull { file -> runCatching { DiagnosticLogFile(file.name, file.readBytes()) }.getOrNull() }
        }.getOrDefault(emptyList())
    }

    private fun rotate(): Boolean {
        val oldest = fileFor(MAX_FILE_COUNT - 1)
        if (oldest.exists() && !oldest.delete()) return false
        for (index in MAX_FILE_COUNT - 2 downTo 0) {
            val source = fileFor(index)
            if (source.exists() && !source.renameTo(fileFor(index + 1))) return false
        }
        return true
    }

    private fun activeFile(): File = fileFor(0)

    private fun fileFor(index: Int): File =
        File(directory, if (index == 0) baseFileName else "$baseFileName.$index")

    private companion object {
        const val DIRECTORY_NAME = "diagnostics"
        const val BASE_FILE_NAME = "app.log"
        const val MAX_FILE_BYTES = 256 * 1024L
        const val MAX_FILE_COUNT = 3
        val LOG_FILE_PATTERN = Regex("app(-[a-z0-9_]+)?\\.log(\\.\\d+)?")
        val timestampFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US)

        /** 进程名只保留安全文件名字符，例如 `:web` → `web`。 */
        fun sanitizeTag(tag: String): String = tag.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9_]"), "_").trim('_')
    }
}
