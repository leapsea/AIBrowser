package com.leapsea.aibrowser.core

import android.app.Application
import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object AppLogger {
    private const val TAG = "AIBrowser"
    private const val FLUSH_TIMEOUT_MS = 1_000L
    @Volatile private var diagnosticStore: RollingDiagnosticLogStore? = null

    /**
     * 持久化写入放到单线程后台执行器：调用方可能是主线程或 WebView 请求线程，
     * 不能为一行日志同步打开文件。单线程保证同一进程内日志顺序不变。
     */
    private val writer: ExecutorService by lazy {
        Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "diagnostic-log").apply { isDaemon = true } }
    }

    /** 初始化尽力而为的私有诊断存储；日志永远不能影响应用行为。 */
    fun initialize(context: Context) {
        diagnosticStore = runCatching {
            RollingDiagnosticLogStore(context.applicationContext.filesDir, processTag(context))
        }.getOrNull()
    }

    /** 不要传入网页正文、表单值或模型输入。 */
    fun info(message: String) = write(Log.INFO, message)

    /**
     * 保留 Logcat 可读性但不记录原始堆栈：异常消息先脱敏并只保留类名，再进入持久化诊断。
     */
    fun error(message: String, error: Throwable? = null) {
        val errorSummary = error?.let { throwable ->
            buildString {
                append(" [")
                append(throwable.javaClass.simpleName)
                throwable.message?.takeIf(String::isNotBlank)?.let {
                    append(": ")
                    append(DiagnosticLogSanitizer.sanitize(it))
                }
                append(']')
            }
        }.orEmpty()
        write(Log.ERROR, message + errorSummary)
    }

    /** 导出前等待已排队的写入落盘（最多 1 秒），使最新日志进入导出包。 */
    internal fun snapshotDiagnosticLogs(): List<DiagnosticLogFile> {
        val store = diagnosticStore ?: return emptyList()
        runCatching { writer.submit {}.get(FLUSH_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
        return store.snapshot()
    }

    private fun write(priority: Int, message: String) {
        val sanitized = DiagnosticLogSanitizer.sanitize(message)
        // 不把 Throwable 交给 Log：原始堆栈可能包含请求参数。
        runCatching {
            Log.println(priority, TAG, sanitized)
            val store = diagnosticStore ?: return
            val level = priorityName(priority)
            writer.execute { store.append(level, sanitized) }
        }
    }

    private fun priorityName(priority: Int): String = when (priority) {
        Log.ERROR -> "ERROR"
        Log.WARN -> "WARN"
        else -> "INFO"
    }

    /** 默认进程返回空串；`com.x:web` 返回 `web`，用于区分各进程的日志文件。 */
    private fun processTag(context: Context): String {
        val processName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Application.getProcessName()
        } else {
            runCatching { File("/proc/self/cmdline").readText().trim('\u0000', ' ') }.getOrNull()
        }.orEmpty()
        return processName.substringAfter(':', "").takeIf { processName.startsWith(context.packageName) }.orEmpty()
    }
}
