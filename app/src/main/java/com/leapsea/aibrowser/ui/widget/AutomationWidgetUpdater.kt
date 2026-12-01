package com.leapsea.aibrowser.ui.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.ComponentName
import com.leapsea.aibrowser.appGraph
import com.leapsea.aibrowser.automation.taskstatus.AutomationTaskStatusPublisher
import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskOverview
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 进程级桥接器，而非 Receiver 实例监听器：Service 存活期间状态变化可立即刷新组件；
 * 组件被系统回调唤醒时也会重新挂接。没有定时轮询或 WebView 访问。
 */
object AutomationWidgetUpdater : AutomationTaskStatusPublisher.Listener {
    private val registered = AtomicBoolean(false)
    @Volatile
    private var applicationContext: Context? = null

    fun ensureRegistered(context: Context) {
        applicationContext = context.applicationContext
        if (registered.compareAndSet(false, true)) {
            context.appGraph.automationTaskStatusPublisher.addListener(this)
        }
    }

    fun refreshAll(context: Context) {
        ensureRegistered(context)
        refresh(context.applicationContext, context.appGraph.automationTaskStatusReader.readOverview())
    }

    override fun onTaskOverviewChanged(overview: AutomationTaskOverview) {
        applicationContext?.let { context -> refresh(context, overview) }
    }

    private fun refresh(context: Context, overview: AutomationTaskOverview) {
        val manager = AppWidgetManager.getInstance(context)
        val component = ComponentName(context, AutomationStatusWidgetProvider::class.java)
        manager.getAppWidgetIds(component).forEach { appWidgetId ->
            manager.updateAppWidget(
                appWidgetId,
                AutomationWidgetRenderer.render(context, overview, manager.getAppWidgetOptions(appWidgetId)),
            )
        }
    }
}
