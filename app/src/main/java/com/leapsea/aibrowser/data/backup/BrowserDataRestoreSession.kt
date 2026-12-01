package com.leapsea.aibrowser.data.backup

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.leapsea.aibrowser.data.localization.AndroidAppLanguageController
import com.leapsea.aibrowser.domain.backup.BrowserDataBackup
import java.util.concurrent.Executor

/** 元数据只描述是否中断；不记录备份内容、Cookie、URL、目录或回滚数据。 */
enum class BrowserRestorePhase { IDLE, PERSISTING, COOKIES, SUCCEEDED, FAILED, INTERRUPTED }
data class BrowserRestoreState(
    val phase: BrowserRestorePhase = BrowserRestorePhase.IDLE,
    val cookieResult: CookieRestoreResult? = null,
) {
    val running: Boolean get() = phase == BrowserRestorePhase.PERSISTING || phase == BrowserRestorePhase.COOKIES
}

/**
 * 一次覆盖操作归进程所有，Activity 只是观察者；配置重建不会提前加载半恢复的会话。
 * 数据库/偏好由 I/O 执行器串行提交，Cookie 通过主线程网关接力，不捕获 Activity。
 * 进程死亡只保留中断标记并提示用户检查，不自动重放外部备份或声称已完成全局回滚。
 */
class BrowserDataRestoreSession(
    context: Context,
    private val coordinator: BrowserDataBackupCoordinator,
    private val cookieGateway: WebViewCookieBackupGateway,
    private val executor: Executor,
) {
    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val journal = appContext.getSharedPreferences("browser_restore_operation", Context.MODE_PRIVATE)
    // 上个进程遗留的标记只用于提示，不能据此恢复 Cookie 写入或自动重试。
    private val mutableState = MutableLiveData(
        BrowserRestoreState(if (journal.getBoolean("unfinished", false)) BrowserRestorePhase.INTERRUPTED else BrowserRestorePhase.IDLE),
    )
    private var finishing = false
    val state: LiveData<BrowserRestoreState> = mutableState
    val current: BrowserRestoreState get() = checkNotNull(mutableState.value)

    fun start(backup: BrowserDataBackup) {
        check(Looper.myLooper() == Looper.getMainLooper())
        // 单次覆盖不允许与第二份备份并发，避免 Cookie 与数据库对应到不同快照。
        check(current.phase == BrowserRestorePhase.IDLE) { "BACKUP_RESTORE_BUSY" }
        finishing = false
        mutableState.value = BrowserRestoreState(BrowserRestorePhase.PERSISTING)
        executor.execute {
            val persisted = runCatching {
                // 先确认标记落盘，再开始实际覆盖；标记失败时不改变业务数据。
                check(journal.edit().putBoolean("unfinished", true).commit())
                coordinator.restoreCoreAndSettings(backup)
            }
            handler.post {
                if (persisted.isFailure) {
                    // 任一补偿失败都按中断报告，不能把尽力回滚表述为完整恢复。
                    val phase = if (persisted.exceptionOrNull()?.suppressed?.isNotEmpty() == true) {
                        BrowserRestorePhase.INTERRUPTED
                    } else BrowserRestorePhase.FAILED
                    finish(BrowserRestoreState(phase))
                } else {
                    // SQLite 与偏好提交后才允许进入 Cookie 阶段。
                    mutableState.value = BrowserRestoreState(BrowserRestorePhase.COOKIES)
                    runCatching {
                        cookieGateway.restore(backup.cookies) { result ->
                            // 语言投影异常也必须收口操作，不能使等待页永久停留在 Cookie 阶段。
                            runCatching { AndroidAppLanguageController.applyInProcess(appContext, backup.settings.appLanguage) }
                                .onSuccess { finish(BrowserRestoreState(BrowserRestorePhase.SUCCEEDED, result)) }
                                .onFailure { finish(BrowserRestoreState(BrowserRestorePhase.INTERRUPTED)) }
                        }
                    }.onFailure { finish(BrowserRestoreState(BrowserRestorePhase.INTERRUPTED)) }
                }
            }
        }
    }

    /** 终态由当前可见 Activity 一次消费；新 Activity 随后从数据库重新装配页面。 */
    fun consumeFinished(): BrowserRestoreState? {
        // running 不能被消费，否则另一个 Activity 会误以为可以开始加载页面。
        val result = current
        if (result.running || result.phase == BrowserRestorePhase.IDLE) return null
        // 观察者消费的是结果元数据，原备份对象随任务闭包结束释放。
        mutableState.value = BrowserRestoreState()
        if (result.phase == BrowserRestorePhase.INTERRUPTED) executor.execute { journal.edit().clear().commit() }
        return result
    }

    private fun finish(result: BrowserRestoreState) {
        // 网关同步抛错与迟到完成回调交错时，终态也只能发布一次。
        if (finishing || !current.running) return
        finishing = true
        // 清除标记也在 I/O 线程完成；观察者收到终态后才可以重建 WebView。
        executor.execute {
            // 只有标记确认清除才宣布本次结束，存储失败保守表现为中断。
            val cleared = journal.edit().clear().commit()
            handler.post {
                mutableState.value = if (cleared) result else BrowserRestoreState(BrowserRestorePhase.INTERRUPTED)
            }
        }
    }
}
