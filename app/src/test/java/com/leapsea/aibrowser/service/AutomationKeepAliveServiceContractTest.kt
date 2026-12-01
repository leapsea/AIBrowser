package com.leapsea.aibrowser.service

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AutomationKeepAliveServiceContractTest {
    // 任务的唯一来源是当前进程中的 Coordinator，Service 不得成为 Intent 持久化任务的恢复入口。
    @Test
    fun `start actions only host existing in memory automation`() {
        val source = sourceFile("java/com/leapsea/aibrowser/service/AutomationKeepAliveService.kt").readText()
        val commandBlock = source.substring(
            source.indexOf("override fun onStartCommand"),
            source.indexOf("val sessions = coordinator.markWaitingForDetachedBrowsers()"),
        )

        // 兼容常量仍可存在于 public companion object，但生产启动路径不能读取 extras 或调用 start。
        assertTrue(commandBlock.contains("ACTION_START,") && commandBlock.contains("ACTION_START_AUTO_BROWSE,"))
        assertTrue(commandBlock.contains("ACTION_START_SITE_CHECK_IN,") && commandBlock.contains("-> Unit"))
        assertTrue(!source.contains("startFromIntentIfNeeded"))
        // 系统可能重投递旧 Intent；其 extras 没有进程内会话的所有权，不能成为恢复凭据。
        assertTrue(!commandBlock.contains("getStringExtra("))
        assertTrue(!commandBlock.contains("coordinator.start("))
    }

    // 空状态返回非粘性并自停，防止系统以 null Intent 重启 Service 后残留空通知宿主。
    // 三个任务域都为空才允许终止，避免误杀当前进程中仍在执行的其他自动化。
    @Test
    fun `empty coordinator state stops service without sticky restart`() {
        val source = sourceFile("java/com/leapsea/aibrowser/service/AutomationKeepAliveService.kt").readText()
        val stateBlock = source.substring(
            source.indexOf("val sessions = coordinator.markWaitingForDetachedBrowsers()"),
            source.indexOf("val promoted = runCatching"),
        )

        assertTrue(stateBlock.contains("sessions.isEmpty()"))
        assertTrue(stateBlock.contains("!autoBrowseState.active"))
        assertTrue(stateBlock.contains("!siteCheckInState.active"))
        // NOT_STICKY 是 kill 后默认关闭的协议，不能让系统重建一个没有任务的前台 Service。
        assertTrue(stateBlock.contains("stopSelf()"))
        assertTrue(stateBlock.contains("return START_NOT_STICKY"))
    }

    // Android Service 依赖框架宿主，源码契约锁定 promotion 异常的终止顺序而不伪造平台异常。
    @Test
    fun `foreground promotion failure stops all hosted automation in safe order`() {
        val source = sourceFile("java/com/leapsea/aibrowser/service/AutomationKeepAliveService.kt").readText()
        // 只检查 promotion 的失败处理块，不让通知构建或正常启动路径的同名调用干扰结果。
        val block = source.substring(source.indexOf("val promoted = runCatching"), source.indexOf("return START_STICKY"))

        // 签到 boundary 先结束，再停止自动浏览，最后暂停规则会话并让 Service 非粘性退出。
        val finish = block.indexOf("siteCheckInCoordinator.finish")
        val autoBrowse = block.indexOf("autoBrowseCoordinator.stop")
        val pause = block.indexOf("coordinator.pauseAll(\"FOREGROUND_PROMOTION_FAILED\")")
        val stop = block.indexOf("stopSelf()")
        val nonSticky = block.indexOf("if (!promoted) return START_NOT_STICKY")
        // stopSelf 必须晚于所有协调器停止调用，避免 Service 销毁监听器时遗留活动自动化。
        assertTrue(
            finish >= 0 && autoBrowse >= 0 && pause >= 0 && stop >= 0 && nonSticky >= 0 &&
                finish < autoBrowse && autoBrowse < pause && pause < stop && stop < nonSticky,
        )
        assertTrue(block.contains("AppLogger.error(\"FOREGROUND_PROMOTION_FAILED\", it)"))
        // 非粘性返回确保系统不会在没有用户新意图时重新托管已失败的任务。
        assertTrue(block.contains("stopSelf()") && block.contains("if (!promoted) return START_NOT_STICKY"))
    }

    private fun sourceFile(path: String): File =
        listOf(File("src/main/$path"), File("app/src/main/$path")).firstOrNull(File::isFile)
            ?: error("Missing source: $path")
}
