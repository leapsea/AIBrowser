package com.leapsea.aibrowser.ui.browser

import android.view.View
import android.view.ViewTreeObserver
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible

/**
 * 内置首页的地址栏呈现：未输入时显示“首页”标签与扫码按钮，点按标签后才切换为输入框。
 * 普通网页始终保持原有的输入框形态，本类不改变其任何行为。
 * 所有方法都在主线程调用；Activity 销毁时调用 [destroy] 释放监听。
 *
 * @param isActiveTabInternalHome 当前 Tab 是否停留在内置首页，每次渲染时实时读取。
 * @param endEditing 结束地址栏输入并收起输入法，与浏览页其他入口共用同一实现。
 */
internal class HomeAddressBarController(
    private val urlInput: EditText,
    private val homeLabel: View,
    private val goButton: View,
    private val scanButton: View,
    private val isActiveTabInternalHome: () -> Boolean,
    private val endEditing: () -> Unit,
) {
    // 只记录输入法可见性的跳变，避免每次布局都重复结束输入。
    private var imeVisible = false
    private val imeLayoutListener = ViewTreeObserver.OnGlobalLayoutListener { onLayoutChanged() }

    fun bind(onScan: () -> Unit) {
        homeLabel.setOnClickListener { beginEditing() }
        scanButton.setOnClickListener { onScan() }
        urlInput.setOnFocusChangeListener { _, _ -> render() }
        urlInput.viewTreeObserver.addOnGlobalLayoutListener(imeLayoutListener)
    }

    /** 首页且未在输入时为标签模式；其余情况恢复输入框与前往按钮。页面或 Tab 变化后由宿主调用。 */
    fun render() {
        val labelMode = isActiveTabInternalHome() && !urlInput.hasFocus()
        homeLabel.isVisible = labelMode
        scanButton.isVisible = labelMode
        goButton.isVisible = !labelMode
        // INVISIBLE 保留布局位置，切回输入框时不引起地址栏内其他控件跳动。
        urlInput.visibility = if (labelMode) View.INVISIBLE else View.VISIBLE
    }

    /** 让地址栏进入输入并弹出输入法；标签模式下输入框不可见时无法获得焦点，必须先恢复可见。 */
    fun beginEditing() {
        urlInput.visibility = View.VISIBLE
        homeLabel.isVisible = false
        if (!urlInput.requestFocus()) return
        val imm = urlInput.context.getSystemService(InputMethodManager::class.java)
        @Suppress("DEPRECATION")
        imm.showSoftInput(urlInput, InputMethodManager.SHOW_IMPLICIT)
    }

    fun destroy() {
        if (urlInput.viewTreeObserver.isAlive) {
            urlInput.viewTreeObserver.removeOnGlobalLayoutListener(imeLayoutListener)
        }
    }

    /**
     * 返回键收起输入法时 EditText 并不会失焦；首页上据此主动结束输入回到标签模式，
     * 否则会停留在“看不到键盘却仍在输入”的状态。普通网页维持原有行为不处理。
     */
    private fun onLayoutChanged() {
        val visible = ViewCompat.getRootWindowInsets(urlInput)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        val hidden = imeVisible && !visible
        imeVisible = visible
        if (hidden && urlInput.hasFocus() && isActiveTabInternalHome()) endEditing()
    }
}
