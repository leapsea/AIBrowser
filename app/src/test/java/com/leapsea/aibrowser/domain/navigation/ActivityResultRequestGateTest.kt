package com.leapsea.aibrowser.domain.navigation

import org.junit.Assert.*
import org.junit.Test

/** 文件选择器与运行时权限共用的单次结果归属合同。 */
class ActivityResultRequestGateTest {
    @Test fun `a second launch cannot replace the result owner`() {
        val gate = ActivityResultRequestGate()
        val first = gate.newRequestId()
        val second = gate.newRequestId()
        assertTrue(gate.tryLaunch(first))
        // 系统选择器尚未返回时，不允许新请求接管原槽位。
        assertFalse(gate.tryLaunch(second))
        assertEquals(first, gate.consumeResult())
        // 同一个结果只能消费一次，重复回调不会落到下一请求。
        assertNull(gate.consumeResult())
        assertTrue(gate.tryLaunch(second))
    }

    @Test fun `failure from another request cannot release occupied slot`() {
        val gate = ActivityResultRequestGate()
        val first = gate.newRequestId()
        val second = gate.newRequestId()
        gate.tryLaunch(first)
        // 迟到的其他请求异常不能释放当前真正发起者的槽位。
        gate.launchFailed(second)
        assertFalse(gate.tryLaunch(second))
        // 发起本身同步失败时没有未来结果，原所有者可以安全释放。
        gate.launchFailed(first)
        assertTrue(gate.tryLaunch(second))
    }
}
