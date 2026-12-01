package com.leapsea.aibrowser.data.checkin

import com.leapsea.aibrowser.domain.checkin.SiteCheckInPhase
import com.leapsea.aibrowser.domain.checkin.SiteCheckInResult
import com.leapsea.aibrowser.domain.checkin.SiteCheckInState
import com.leapsea.aibrowser.domain.checkin.SiteCheckInUiSettings
import com.leapsea.aibrowser.domain.checkin.SiteCheckInUiSettingsRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 记录器测试直接投递状态快照，等价于 Activity 已离页但进程级监听器仍收到 Coordinator 终态。
 * active 状态不允许落盘，防止冷启动误把历史展示解释成任务恢复。
 * 重复相同终态必须保持时间不变，保护 listener 重订阅和 finish 幂等。
 */
class SiteCheckInResultRecorderTest {
    @Test
    fun `terminal result survives a cold read`() {
        // 当前页面启动上下文来自 Tab，不再持久化独立页的预选 group。
        val repository = MemorySettingsRepository(SiteCheckInUiSettings())
        val recorder = recorder(repository)
        val terminal = SiteCheckInState(
            requestId = "request-1",
            siteId = "nodeloc",
            targetGroupId = "executed-group",
            phase = SiteCheckInPhase.OFF,
            result = SiteCheckInResult.SUCCESS,
            updatedAtEpochMs = 456L,
        )
        // 直接调用 listener 路径，不需要可见 Activity 或 WebView。
        recorder.onSiteCheckInStateChanged(terminal)

        // 新的 repository 读取语义模拟页面不在前台时终态先落盘、之后用户再次打开配置页。
        val coldRead = repository.load()
        assertEquals("executed-group", coldRead.lastResultGroupId)
        assertEquals(SiteCheckInResult.SUCCESS, coldRead.lastResult)
        assertEquals(456L, coldRead.lastResultAtEpochMs)
    }

    @Test
    fun `active and duplicate terminal states never rewrite history`() {
        val repository = MemorySettingsRepository()
        val recorder = recorder(repository)
        val active = SiteCheckInState(
            requestId = "request-2",
            targetGroupId = "group-a",
            phase = SiteCheckInPhase.EXECUTING,
            updatedAtEpochMs = 10L,
        )
        recorder.onSiteCheckInStateChanged(active)
        // active 缺少终态 result，冷启动只允许看到旧历史而不能看到“仍在执行”。
        assertNull(repository.load().lastResult)

        val terminal = active.copy(
            phase = SiteCheckInPhase.OFF,
            result = SiteCheckInResult.ALREADY_CHECKED_IN,
            updatedAtEpochMs = 20L,
        )
        recorder.onSiteCheckInStateChanged(terminal)
        // 相同快照模拟 Coordinator 或 recorder 重新订阅后的重复投递。
        recorder.onSiteCheckInStateChanged(terminal)

        assertEquals(1, repository.saveCount)
        assertEquals(20L, repository.load().lastResultAtEpochMs)
    }

    @Test
    fun `persistence failure never escapes the observer callback`() {
        // 该仓储在保存时抛错，但 load 仍可用，精确覆盖 commit 失败而非配置页未初始化。
        val recorder = SiteCheckInResultRecorder(FailingSaveSettingsRepository())
        val terminal = SiteCheckInState(
            targetGroupId = "group-a",
            phase = SiteCheckInPhase.OFF,
            result = SiteCheckInResult.SUCCESS,
            updatedAtEpochMs = 30L,
        )
        // 若异常逃出 listener，Coordinator.finish 将无法继续释放同组自动浏览边界。
        recorder.onSiteCheckInStateChanged(terminal)
        // 测试能走到此处即证明观测器失败没有改写或中断终态调度调用栈。
    }

    @Test
    fun `load failure never escapes the observer callback`() {
        // 该场景不应写入任何替代值；写入默认结果会让用户误以为远端签到已完成或已取消。
        val recorder = SiteCheckInResultRecorder(FailingLoadSettingsRepository())
        val terminal = SiteCheckInState(
            targetGroupId = "group-a",
            phase = SiteCheckInPhase.OFF,
            result = SiteCheckInResult.SUCCESS,
            updatedAtEpochMs = 31L,
        )
        // 去重前的读取同样属于观测路径，失败时不能阻塞 Coordinator.finish 的续作释放。
        recorder.onSiteCheckInStateChanged(terminal)
        // 无断言的目的就是验证 callback 完整返回；任何未吞掉的异常都会使该测试失败。
    }

    private fun recorder(repository: MemorySettingsRepository): SiteCheckInResultRecorder =
        // 本测试直接投递 listener，不调用 start，因此不需要 Coordinator 或 WebView。
        // 这让持久化容错可以独立验证，不会被网络状态或执行器生命周期遮蔽。
        SiteCheckInResultRecorder(repository)

    private class MemorySettingsRepository(initial: SiteCheckInUiSettings = SiteCheckInUiSettings()) :
        SiteCheckInUiSettingsRepository {
        // 内存实现使测试能观察写入次数，而不会依赖 Android SharedPreferences 或磁盘时间。
        private var current = initial
        var saveCount = 0
            private set

        override fun load(): SiteCheckInUiSettings = current

        override fun save(settings: SiteCheckInUiSettings) {
            saveCount += 1
            current = settings
        }
    }

    private class FailingSaveSettingsRepository : SiteCheckInUiSettingsRepository {
        override fun load(): SiteCheckInUiSettings = SiteCheckInUiSettings()

        override fun save(settings: SiteCheckInUiSettings) {
            // 模拟 SharedPreferences.commit 失败；记录器只能降级日志，不能影响自动化状态机。
            error("disk unavailable")
        }
    }

    private class FailingLoadSettingsRepository : SiteCheckInUiSettingsRepository {
        // 模拟被系统清理或 I/O 异常的偏好文件，而非业务上不存在的签到记录。
        override fun load(): SiteCheckInUiSettings = error("storage unreadable")

        override fun save(settings: SiteCheckInUiSettings) {
            // load 已失败，save 不应执行；保留实现仅满足仓储接口。
        }
    }
}
