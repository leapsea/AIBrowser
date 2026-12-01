package com.leapsea.aibrowser.ui.miniwindow

/**
 * PiP 在本地基于单调时钟格式化时长，避免每秒发布全局任务快照。
 * 负差可能来自测试时钟或设备异常，统一钳制为零而不显示负运行时间。
 */
object AutomationRuntimeFormatter {
    fun formatElapsedNanos(startedAtNanos: Long, nowNanos: Long): String =
        formatElapsedSeconds(elapsedParts(startedAtNanos, nowNanos).totalSeconds)

    fun elapsedParts(startedAtNanos: Long, nowNanos: Long): RuntimeParts {
        val elapsedSeconds = ((nowNanos - startedAtNanos).coerceAtLeast(0) / NANOS_PER_SECOND)
        return RuntimeParts.fromElapsedSeconds(elapsedSeconds)
    }

    /**
     * 剩余时间向上取整：一秒内仍显示 1，只有到达或越过截止点才显示 0。
     * 使用减一后整除避免 `remaining + 1s - 1` 在极端输入下溢出。
     */
    fun remainingSeconds(deadlineAtNanos: Long, nowNanos: Long): Long {
        val remainingNanos = (deadlineAtNanos - nowNanos).coerceAtLeast(0)
        return if (remainingNanos == 0L) 0L else (remainingNanos - 1L) / NANOS_PER_SECOND + 1L
    }

    // 小窗文本采用固定时钟格式；本地化仅用于 Activity 中的可访问自然语言描述。
    fun formatElapsedSeconds(totalSeconds: Long): String {
        val parts = RuntimeParts.fromElapsedSeconds(totalSeconds)
        return if (parts.hours > 0) {
            "%d:%02d:%02d".format(parts.hours, parts.minutes, parts.seconds)
        } else {
            "%02d:%02d".format(parts.minutes, parts.seconds)
        }
    }

    /**
     * 分量与总秒数同时保留，避免显示文本和 TalkBack 描述各自重复除法后出现边界不一致。
     * 小时不补零，分钟和秒始终两位，符合 PiP 狭窄区域的固定可读宽度。
     */
    data class RuntimeParts(
        val totalSeconds: Long,
        val hours: Long,
        val minutes: Long,
        val seconds: Long,
    ) {
        companion object {
            // 允许测试时钟和异常设备给出负值，但展示层必须安全回落到 00:00。
            fun fromElapsedSeconds(totalSeconds: Long): RuntimeParts {
                val safeSeconds = totalSeconds.coerceAtLeast(0)
                return RuntimeParts(
                    totalSeconds = safeSeconds,
                    hours = safeSeconds / SECONDS_PER_HOUR,
                    minutes = safeSeconds % SECONDS_PER_HOUR / SECONDS_PER_MINUTE,
                    seconds = safeSeconds % SECONDS_PER_MINUTE,
                )
            }
        }
    }

    private const val NANOS_PER_SECOND = 1_000_000_000L
    private const val SECONDS_PER_MINUTE = 60L
    private const val SECONDS_PER_HOUR = 60L * SECONDS_PER_MINUTE
}
