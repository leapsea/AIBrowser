package com.leapsea.aibrowser.ui.settings

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** 设置页只返回进程内快照令牌，绝不在 Intent 中传递备份 JSON 或 Cookie。 */
object BrowserDataTransferContract {
    const val EXTRA_RESTORE_TOKEN = "browser_data_restore_token"

    /**
     * 默认名称使用设备当前时区的公历日期，便于用户区分多份手动备份。
     * 固定 ASCII 格式不会因界面语言改变文件名，也不包含目录信息。
     */
    fun defaultExportFileName(
        now: Date = Date(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): String {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply {
            this.timeZone = timeZone
        }.format(now)
        return "aibrowser-backup-$day.json"
    }
}
