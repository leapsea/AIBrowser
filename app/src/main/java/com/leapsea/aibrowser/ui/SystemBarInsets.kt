package com.leapsea.aibrowser.ui

import android.app.Activity
import android.os.Build
import android.view.View
import android.view.WindowInsets

/** 让应用内容避开状态栏与导航栏，同时保留沉浸式（edge-to-edge）窗口行为。 */
internal fun Activity.applySystemBarInsets(root: View) {
    val initialLeft = root.paddingLeft
    val initialTop = root.paddingTop
    val initialRight = root.paddingRight
    val initialBottom = root.paddingBottom

    root.setOnApplyWindowInsetsListener { view, windowInsets ->
        if (Build.VERSION.SDK_INT >= 30) {
            val safeInsets = windowInsets.getInsets(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            view.setPadding(
                initialLeft + safeInsets.left,
                initialTop + safeInsets.top,
                initialRight + safeInsets.right,
                initialBottom + safeInsets.bottom,
            )
        } else {
            @Suppress("DEPRECATION")
            view.setPadding(
                initialLeft + windowInsets.systemWindowInsetLeft,
                initialTop + windowInsets.systemWindowInsetTop,
                initialRight + windowInsets.systemWindowInsetRight,
                initialBottom + windowInsets.systemWindowInsetBottom,
            )
        }
        windowInsets
    }
    root.requestApplyInsets()
}
