package com.leapsea.aibrowser.domain.checkin

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 门禁测试刻意不提供“失败后 reset”场景。
 * 若未来需要再次尝试，必须由用户新建 requestId，
 * 而不是让同一公开动作在网络或回调失败后重放。
 */
class OneShotAttemptGateTest {
    @Test
    fun `a request can consume its click path only once`() {
        val gate = OneShotAttemptGate()

        assertTrue(gate.tryConsume())
        // 这里不提供 reset：失败、超时和结果不明都必须由新 requestId 重新开始。
        assertFalse(gate.tryConsume())
        assertFalse(gate.tryConsume())
    }
}
