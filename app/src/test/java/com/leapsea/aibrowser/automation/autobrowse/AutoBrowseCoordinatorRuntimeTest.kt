package com.leapsea.aibrowser.automation.autobrowse

import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseMessage
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 通过可注入单调时钟验证会话边界，不使用 wall clock 以免测试受系统时间调整影响。
 * 此处只验证事实源，不涉及阅读停留配置或任何自动浏览状态转移策略。
 */
class AutoBrowseCoordinatorRuntimeTest {
    @Test
    fun `new start resets monotonic session origin while updates preserve it`() {
        val moments = ArrayDeque(listOf(101L, 202L))
        val coordinator = AutoBrowseCoordinator(monotonicNowNanos = { moments.removeFirst() })

        // 状态推进不能重置会话计时；只有新的 start 才能创建另一段运行时长。
        coordinator.start("tab-1", "nodeloc", AutoBrowseMessage.WaitingForListReady)
        coordinator.update(AutoBrowseStatus.EXTRACTING_LIST, AutoBrowseMessage.WaitingForListReady)
        assertEquals(101L, coordinator.currentState().startedAtMonotonicNanos)

        coordinator.stop()
        assertNull(coordinator.currentState().startedAtMonotonicNanos)
        coordinator.start("tab-2", "nodeloc", AutoBrowseMessage.WaitingForListReady)
        assertEquals(202L, coordinator.currentState().startedAtMonotonicNanos)
    }

    @Test
    fun `topic reading creates one deadline and later phase clears it`() {
        val moments = ArrayDeque(listOf(1_000L, 2_000_000_000L))
        val coordinator = AutoBrowseCoordinator(monotonicNowNanos = { moments.removeFirst() })

        coordinator.start("tab-1", "nodeloc", AutoBrowseMessage.WaitingForListReady)
        coordinator.beginTopicReading("topic-1", "Topic", 80_001L)

        assertEquals(82_001_000_000L, coordinator.currentState().currentTopicDeadlineMonotonicNanos)
        assertEquals(AutoBrowseMessage.ReadingTopic("Topic", 81L), coordinator.currentState().message)

        // 同一阅读阶段的并行计数更新不能重置截止点。
        coordinator.update(
            AutoBrowseStatus.READING_TOPIC,
            coordinator.currentState().message,
            visitedCount = 2,
        )
        assertEquals(82_001_000_000L, coordinator.currentState().currentTopicDeadlineMonotonicNanos)

        coordinator.update(AutoBrowseStatus.LOADING_TOPIC, AutoBrowseMessage.TopicFinished)
        assertNull(coordinator.currentState().currentTopicDeadlineMonotonicNanos)
    }
}
