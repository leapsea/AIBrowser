package com.leapsea.aibrowser.domain.webdisplay

/** 应用级网页显示偏好；不随 Tab、分组或站点 Profile 复制。 */
data class WebDisplaySettings(
    val textZoomPercent: Int = TextZoomPolicy.DEFAULT_PERCENT,
)

interface WebDisplaySettingsRepository {
    fun load(): WebDisplaySettings
    fun save(settings: WebDisplaySettings)
}

/**
 * WebView.textZoom 使用百分比；离散刻度避免滑动时产生大量无意义偏好值。
 * 80%–200% 覆盖轻度压缩到辅助阅读放大，100% 保持 WebView 默认行为。
 */
object TextZoomPolicy {
    const val MIN_PERCENT = 80
    const val MAX_PERCENT = 200
    // 5% 步进兼容旧版 10% 刻度保存的值，升级后无需迁移。
    const val STEP_PERCENT = 5
    const val DEFAULT_PERCENT = 100
    const val MAX_PROGRESS = (MAX_PERCENT - MIN_PERCENT) / STEP_PERCENT

    fun requireSelectable(percent: Int): Int {
        require(percent in MIN_PERCENT..MAX_PERCENT && (percent - MIN_PERCENT) % STEP_PERCENT == 0) {
            "网页字号必须在 80% 到 200% 之间，且为 5% 的整倍刻度"
        }
        return percent
    }

    /** 旧版或损坏偏好先夹取再就近对齐，不得让异常值进入 WebSettings。 */
    fun normalizeStored(percent: Int): Int {
        val bounded = percent.coerceIn(MIN_PERCENT, MAX_PERCENT)
        val steps = (bounded - MIN_PERCENT + STEP_PERCENT / 2) / STEP_PERCENT
        return MIN_PERCENT + steps * STEP_PERCENT
    }

    fun fromProgress(progress: Int): Int = MIN_PERCENT +
        progress.coerceIn(0, MAX_PROGRESS) * STEP_PERCENT

    fun toProgress(percent: Int): Int =
        (normalizeStored(percent) - MIN_PERCENT) / STEP_PERCENT
}
