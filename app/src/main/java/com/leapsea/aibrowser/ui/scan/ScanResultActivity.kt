package com.leapsea.aibrowser.ui.scan

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.domain.scan.ScanResultUrlPolicy
import com.leapsea.aibrowser.ui.base.BaseChildActivity

/**
 * 扫码结果只保存在当前 Activity 的启动 Intent 中，不写入历史或文件。
 * 复制入口始终存在；网页按钮只在显式 HTTP(S) 地址校验通过后出现。
 * 点击网页按钮仅回传目标给浏览页，结果页本身不创建 WebView 或 Tab。
 * 浏览页会再次验证回传值，防止跨页面结果被错误信任。
 */
class ScanResultActivity : BaseChildActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val value = intent.getStringExtra(EXTRA_RESULT)
            ?.takeIf { it.isNotBlank() && it.length <= MAX_RESULT_LENGTH }
            ?: run { finish(); return }
        setChildContentView(R.layout.activity_scan_result, R.string.scan_result_title)
        findViewById<TextView>(R.id.scan_result_value).text = value
        findViewById<Button>(R.id.scan_result_copy).setOnClickListener {
            val clipboard = getSystemService(ClipboardManager::class.java)
            clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.scan_result_label), value))
            Toast.makeText(this, R.string.scan_copied, Toast.LENGTH_SHORT).show()
        }
        val url = ScanResultUrlPolicy.openableUrl(value)
        findViewById<Button>(R.id.scan_result_open).apply {
            visibility = if (url == null) View.GONE else View.VISIBLE
            setOnClickListener {
                if (url != null) {
                    setResult(RESULT_OK, Intent().putExtra(EXTRA_OPEN_URL, url))
                    finish()
                }
            }
        }
    }

    companion object {
        const val EXTRA_RESULT = "com.leapsea.aibrowser.scan.RESULT"
        const val EXTRA_OPEN_URL = "com.leapsea.aibrowser.scan.OPEN_URL"
        const val MAX_RESULT_LENGTH = 8192
    }
}
