package com.leapsea.aibrowser.ui.settings

import android.app.Activity
import android.widget.Button
import android.widget.TextView
import com.leapsea.aibrowser.AppGraph
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.core.DiagnosticLogExporter

/** “诊断”分区绑定器：导出脱敏诊断日志；打包在 IO 线程执行，分享面板回到主线程打开。 */
internal class DiagnosticsSettingsSection(
    private val activity: Activity,
    private val graph: AppGraph,
) {
    private lateinit var diagnosticStatus: TextView

    fun bind() {
        diagnosticStatus = activity.findViewById(R.id.diagnostic_logs_status)
        activity.findViewById<Button>(R.id.export_diagnostic_logs_button).setOnClickListener { exportDiagnosticLogs() }
    }

    private fun exportDiagnosticLogs() {
        diagnosticStatus.setText(R.string.diagnostic_logs_exporting)
        // 打包只使用应用级 Context，后台任务不持有页面引用。
        val context = activity.applicationContext
        graph.ioExecutor.execute {
            runCatching { DiagnosticLogExporter(context).export() }
                .onSuccess { archive ->
                    activity.runOnUiThread {
                        // 页面已关闭时不再弹出分享面板。
                        if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        runCatching { DiagnosticLogExporter(context).share(activity, archive) }
                            .onSuccess { diagnosticStatus.setText(R.string.diagnostic_logs_exported) }
                            .onFailure { diagnosticStatus.setText(R.string.diagnostic_logs_export_failed) }
                    }
                }
                .onFailure {
                    // 打包失败只显示通用文案，不把异常细节写到界面上。
                    activity.runOnUiThread { diagnosticStatus.setText(R.string.diagnostic_logs_export_failed) }
                }
        }
    }
}
