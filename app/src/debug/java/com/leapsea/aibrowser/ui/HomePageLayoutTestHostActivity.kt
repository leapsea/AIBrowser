package com.leapsea.aibrowser.ui

import android.app.Activity
import android.os.Bundle
import android.widget.FrameLayout

class HomePageLayoutTestHostActivity : Activity() {
    // 不继承 ThemedActivity，因此不会创建 AppGraph 或触达 SQLite；Application 仍可能读取语言偏好。
    // Manifest 以 exported=false 且无 intent-filter 限制入口，生产 source set 不包含该类。
    lateinit var webViewHost: FrameLayout
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 单一空容器让 instrumentation 完全控制 WebView 的尺寸和生命周期。
        webViewHost = FrameLayout(this)
        setContentView(webViewHost)
    }
}
