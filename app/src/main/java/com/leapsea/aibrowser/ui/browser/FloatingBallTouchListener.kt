package com.leapsea.aibrowser.ui.browser

import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import kotlin.math.abs

class FloatingBallTouchListener(
    private val container: ViewGroup,
) : View.OnTouchListener {
    private var downRawX = 0f
    private var downRawY = 0f
    private var startX = 0f
    private var startY = 0f

    override fun onTouch(view: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                startX = view.x
                startY = view.y
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val targetX = startX + event.rawX - downRawX
                val targetY = startY + event.rawY - downRawY
                view.x = targetX.coerceIn(0f, (container.width - view.width).coerceAtLeast(0).toFloat())
                view.y = targetY.coerceIn(0f, (container.height - view.height).coerceAtLeast(0).toFloat())
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (abs(event.rawX - downRawX) < CLICK_SLOP && abs(event.rawY - downRawY) < CLICK_SLOP) {
                    view.performClick()
                }
                return true
            }
        }
        return false
    }

    companion object {
        private const val CLICK_SLOP = 16f
    }
}
