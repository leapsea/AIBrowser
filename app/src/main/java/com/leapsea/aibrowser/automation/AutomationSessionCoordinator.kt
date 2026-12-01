package com.leapsea.aibrowser.automation

import com.leapsea.aibrowser.domain.automation.AutomationSession
import com.leapsea.aibrowser.domain.automation.SessionStatus
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

/**
 * 协调保留 WebView 标签页的独立自动化会话。
 *
 * 会话只属于当前应用进程：进程被系统或用户终止后，新的协调器必须从空状态开始，
 * 不能把可能已失效的网页上下文、登录态或执行步骤恢复回来。
 */
class AutomationSessionCoordinator {
    fun interface Listener {
        fun onSessionsChanged(sessions: List<AutomationSession>)
    }

    private val listeners = CopyOnWriteArraySet<Listener>()
    private val sessions = ConcurrentHashMap<String, AutomationSession>()
    private val attachedTabs = ConcurrentHashMap.newKeySet<String>()

    fun currentSession(tabId: String): AutomationSession? = sessions[tabId]

    fun activeSessions(): List<AutomationSession> = sessions.values
        .filter { it.active }
        .sortedBy { it.updatedAtEpochMs }

    fun isBrowserAttached(tabId: String): Boolean = tabId in attachedTabs

    fun addListener(listener: Listener) {
        listeners += listener
        listener.onSessionsChanged(activeSessions())
    }

    fun removeListener(listener: Listener) {
        listeners -= listener
    }

    fun attachBrowser(tabId: String): AutomationSession? {
        attachedTabs += tabId
        return sessions[tabId]
    }

    fun detachBrowser(tabId: String) {
        attachedTabs -= tabId
        sessions[tabId]?.takeIf { it.active }?.let { session ->
            update(
                session.copy(
                    status = SessionStatus.WAITING_FOR_BROWSER,
                    updatedAtEpochMs = now(),
                    lastMessage = "TAB_DETACHED_WAITING_FOR_BROWSER",
                )
            )
        }
    }

    fun start(tabId: String, ruleId: String, currentUrl: String): AutomationSession {
        val session = AutomationSession(
            tabId = tabId,
            active = true,
            ruleId = ruleId,
            nextStepIndex = 0,
            currentUrl = currentUrl,
            status = if (isBrowserAttached(tabId)) SessionStatus.RUNNING else SessionStatus.WAITING_FOR_BROWSER,
            updatedAtEpochMs = now(),
            lastMessage = "AUTOMATION_STARTED",
        )
        update(session)
        return session
    }

    fun resumeInBrowser(tabId: String, currentUrl: String): AutomationSession? {
        val session = sessions[tabId]?.takeIf { it.active } ?: return null
        return session.copy(
            currentUrl = currentUrl,
            status = SessionStatus.RUNNING,
            updatedAtEpochMs = now(),
        ).also(::update)
    }

    fun checkpoint(tabId: String, nextStep: Int, currentUrl: String, message: String): AutomationSession? {
        val session = sessions[tabId]?.takeIf { it.active } ?: return null
        return session.copy(
            nextStepIndex = nextStep,
            currentUrl = currentUrl,
            status = SessionStatus.RUNNING,
            updatedAtEpochMs = now(),
            lastMessage = message,
        ).also(::update)
    }

    fun markWaitingForDetachedBrowsers(): List<AutomationSession> {
        activeSessions().filter { !isBrowserAttached(it.tabId) }.forEach { session ->
            update(
                session.copy(
                    status = SessionStatus.WAITING_FOR_BROWSER,
                    updatedAtEpochMs = now(),
                    lastMessage = "RETURN_TO_BROWSER_REQUIRED",
                )
            )
        }
        return activeSessions()
    }

    fun complete(tabId: String, message: String = "RULE_COMPLETED") {
        finish(tabId, SessionStatus.COMPLETED, message)
    }

    fun fail(tabId: String, message: String) {
        finish(tabId, SessionStatus.FAILED, message)
    }

    fun pause(tabId: String, message: String = "PAUSED_BY_USER") {
        val session = sessions[tabId]
            ?.takeIf { it.active }
            ?: return
        update(
            session.copy(
                active = false,
                status = SessionStatus.PAUSED,
                updatedAtEpochMs = now(),
                lastMessage = message,
            )
        )
    }

    fun pauseAll(message: String = "PAUSED_ALL_BY_USER") {
        activeSessions().forEach { session ->
            update(
                session.copy(
                    active = false,
                    status = SessionStatus.PAUSED,
                    updatedAtEpochMs = now(),
                    lastMessage = message,
                )
            )
        }
    }

    private fun finish(tabId: String, status: SessionStatus, message: String) {
        val session = sessions[tabId] ?: return
        update(
            session.copy(
                active = false,
                status = status,
                updatedAtEpochMs = now(),
                lastMessage = message,
            )
        )
    }

    @Synchronized
    private fun update(session: AutomationSession) {
        // ConcurrentHashMap 是当前进程中唯一会话真相；禁止在此处落盘，避免重启后恢复任务。
        sessions[session.tabId] = session
        notifyListeners()
    }

    private fun notifyListeners() {
        val snapshot = activeSessions()
        listeners.forEach { it.onSessionsChanged(snapshot) }
    }

    private fun now() = System.currentTimeMillis()
}
