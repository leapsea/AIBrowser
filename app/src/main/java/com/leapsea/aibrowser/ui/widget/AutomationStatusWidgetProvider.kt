package com.leapsea.aibrowser.ui.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import com.leapsea.aibrowser.appGraph

/** Android 桌面组件入口。Receiver 与浏览器、服务同处 :web，以消费进程内发布器。 */
class AutomationStatusWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        AutomationWidgetUpdater.ensureRegistered(context)
        val overview = context.appGraph.automationTaskStatusReader.readOverview()
        appWidgetIds.forEach { id ->
            appWidgetManager.updateAppWidget(
                id,
                AutomationWidgetRenderer.render(context, overview, appWidgetManager.getAppWidgetOptions(id)),
            )
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: android.os.Bundle,
    ) {
        AutomationWidgetUpdater.ensureRegistered(context)
        appWidgetManager.updateAppWidget(
            appWidgetId,
            AutomationWidgetRenderer.render(context, context.appGraph.automationTaskStatusReader.readOverview(), newOptions),
        )
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        // 部分 Launcher 只会发送通用更新广播；这里恢复事件桥接即可，无需轮询。
        if (intent.action == AppWidgetManager.ACTION_APPWIDGET_UPDATE) {
            AutomationWidgetUpdater.ensureRegistered(context)
        }
    }
}
