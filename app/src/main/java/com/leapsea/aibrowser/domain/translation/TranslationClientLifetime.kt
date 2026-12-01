package com.leapsea.aibrowser.domain.translation

/**
 * 一个翻译客户端的不可逆生命周期；发送 IPC 与 close 共用同一把锁。
 * 这使排队中的 prepare 不会在 close 之后才创建远端 Translator。
 */
class TranslationClientLifetime {
    @Volatile
    var isClosed: Boolean = false
        private set

    @Synchronized
    fun whileOpen(action: () -> Unit): Boolean {
        if (isClosed) return false
        // 同步发送完成后才允许 close 接管，避免先关闭远端再迟到发送 prepare。
        action()
        return true
    }

    @Synchronized
    fun close(release: () -> Unit) {
        if (isClosed) return
        // 先封闭新工作和迟到回调，再清理已排队/在途调用和远端实例。
        isClosed = true
        release()
    }
}
