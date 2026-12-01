package com.leapsea.aibrowser.domain.autobrowse

import kotlin.random.Random

/**
 * 生成单个话题的阅读窗口与滚动节奏。
 *
 * 页面自己负责统计当前视口中帖子的曝光秒数；浏览器只负责提供一个宽容、
 * 不机械的阅读窗口，不尝试在本地复刻服务端的计分公式。
 */
class AutoBrowseReadingPacingPolicy(
    private val randomLong: (from: Long, until: Long) -> Long =
        { from, until -> Random.Default.nextLong(from, until) },
) {
    fun topicReadingWindowMs(timing: AutoBrowseTiming): Long =
        jittered(timing.totalDwellTimeMs, timing.dwellTimeJitterMs)

    fun nextScrollDelayMs(timing: AutoBrowseTiming): Long {
        val delay = jittered(timing.scrollIntervalMs, timing.scrollIntervalJitterMs)
        if (delay % MILLIS_PER_SECOND != 0L) return delay

        // 即使随机结果恰好落在整秒，也作一个很小的毫秒级偏移。
        val configuredUpperBound = timing.scrollIntervalMs + timing.scrollIntervalJitterMs
        return if (delay + NON_INTEGER_SECOND_OFFSET_MS <= configuredUpperBound) {
            delay + NON_INTEGER_SECOND_OFFSET_MS
        } else {
            delay - NON_INTEGER_SECOND_OFFSET_MS
        }
    }

    private fun jittered(baseMs: Long, jitterMs: Long): Long =
        if (jitterMs == 0L) baseMs else randomLong(baseMs - jitterMs, baseMs + jitterMs + 1L)

    private companion object {
        const val MILLIS_PER_SECOND = 1_000L
        const val NON_INTEGER_SECOND_OFFSET_MS = 137L
    }
}
