package com.leapsea.aibrowser.ui.browser

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.view.isVisible
import com.leapsea.aibrowser.domain.webmedia.WebMediaResource

/**
 * 投影当前 Tab 的媒体权限状态，并只为本次新请求播放一次渐变脉冲。
 * 资源嗅探开启时在同一容器内显示静态嗅探图标（不播放脉冲），与媒体图标共同计算预留宽度。
 * 图标容器位于刷新按钮左侧；通常保持输入框两端留白一致，状态图标出现时避免覆盖网址。
 */
class AddressBarMediaIndicatorController(
    private val urlInput: EditText,
    private val actionSlotWidth: Int,
    private val container: LinearLayout,
    private val cameraIndicator: ImageView,
    private val microphoneIndicator: ImageView,
    private val sniffIndicator: ImageView,
    private val primaryColor: Int,
    private val regularColor: Int,
) {
    private val initialInputEndPadding = urlInput.paddingEnd
    private var occupiedIndicatorWidth = 0
    private val pulseAnimators = mutableMapOf<ImageView, ObjectAnimator>()
    // 最近一次媒体状态；嗅探状态单独变化时据此重新计算容器可见性。
    private var mediaResources: Set<WebMediaResource> = emptySet()

    /** emphasized 只包含刚触发的资源；普通 Tab 切换不会重复播放提示动画。 */
    fun render(
        resources: Set<WebMediaResource>,
        emphasized: Set<WebMediaResource> = emptySet(),
    ) {
        renderIndicator(cameraIndicator, WebMediaResource.CAMERA, resources, emphasized)
        renderIndicator(microphoneIndicator, WebMediaResource.MICROPHONE, resources, emphasized)
        mediaResources = resources
        updateContainer()
    }

    /** 当前 Tab 的嗅探开关投影；图标固定使用主题色，表示持续生效的模式而非一次性事件。 */
    fun renderSniffing(active: Boolean) {
        sniffIndicator.isVisible = active
        updateContainer()
    }

    /** 任一状态图标可见时显示容器，并按可见图标总宽为网址预留空间。 */
    private fun updateContainer() {
        val indicators = listOf(sniffIndicator, cameraIndicator, microphoneIndicator)
        container.isVisible = mediaResources.isNotEmpty() || sniffIndicator.isVisible
        occupiedIndicatorWidth = indicators
            .filter { it.isVisible }
            .sumOf { it.layoutParams.width.coerceAtLeast(0) }
        updateInputEndPadding()
    }

    /** 普通状态沿用 XML 的对称留白；状态图标可见时才为其预留文字空间。 */
    private fun updateInputEndPadding() {
        val reservedWidth = if (occupiedIndicatorWidth > 0) {
            actionSlotWidth + occupiedIndicatorWidth + initialInputEndPadding
        } else {
            initialInputEndPadding
        }
        if (urlInput.paddingEnd == reservedWidth) return
        urlInput.setPaddingRelative(
            urlInput.paddingStart,
            urlInput.paddingTop,
            reservedWidth,
            urlInput.paddingBottom,
        )
    }

    /** Activity 销毁时解除 Animator 对地址栏 View 的引用，并恢复 XML 初始间距。 */
    fun destroy() {
        stopPulse(cameraIndicator)
        stopPulse(microphoneIndicator)
        urlInput.setPaddingRelative(
            urlInput.paddingStart,
            urlInput.paddingTop,
            initialInputEndPadding,
            urlInput.paddingBottom,
        )
    }

    /** 隐藏会同步终止动画，已显示资源则保留正在进行的首次脉冲。 */
    private fun renderIndicator(
        indicator: ImageView,
        resource: WebMediaResource,
        resources: Set<WebMediaResource>,
        emphasized: Set<WebMediaResource>,
    ) {
        if (resource !in resources) {
            stopPulse(indicator)
            indicator.alpha = 1f
            indicator.visibility = View.GONE
            return
        }
        indicator.visibility = View.VISIBLE
        when {
            resource in emphasized -> startPulse(indicator)
            indicator !in pulseAnimators -> setTint(indicator, regularColor)
        }
    }

    /** 主题色只用于短时提醒，动画自然结束后统一落到次要文字色。 */
    private fun startPulse(indicator: ImageView) {
        stopPulse(indicator)
        indicator.alpha = 1f
        setTint(indicator, primaryColor)
        // 尊重系统“移除动画”设置；关闭动画时直接显示稳定的常规状态。
        if (!ValueAnimator.areAnimatorsEnabled()) {
            setTint(indicator, regularColor)
            return
        }
        val animator = ObjectAnimator.ofFloat(indicator, View.ALPHA, 1f, MIN_PULSE_ALPHA).apply {
            duration = PULSE_HALF_CYCLE_MS
            repeatCount = PULSE_REPEAT_COUNT
            repeatMode = ValueAnimator.REVERSE
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (pulseAnimators[indicator] !== animation) return
                    pulseAnimators.remove(indicator)
                    indicator.alpha = 1f
                    if (indicator.visibility == View.VISIBLE) setTint(indicator, regularColor)
                }
            })
        }
        pulseAnimators[indicator] = animator
        animator.start()
    }

    /** 先从所有权 Map 移除再取消，旧 Animator 的结束回调不会覆盖新状态。 */
    private fun stopPulse(indicator: ImageView) {
        pulseAnimators.remove(indicator)?.cancel()
    }

    /** 使用 tint 而非替换 drawable，两个状态始终复用同一矢量图标。 */
    private fun setTint(indicator: ImageView, color: Int) {
        indicator.imageTintList = ColorStateList.valueOf(color)
    }

    private companion object {
        // 六个半周期约 2.9 秒，低频渐变不会造成高频闪烁。
        const val PULSE_HALF_CYCLE_MS = 480L
        const val PULSE_REPEAT_COUNT = 5
        const val MIN_PULSE_ALPHA = 0.42f
    }
}
