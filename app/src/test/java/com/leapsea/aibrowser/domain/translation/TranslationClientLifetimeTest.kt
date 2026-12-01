package com.leapsea.aibrowser.domain.translation

import org.junit.Assert.*
import org.junit.Test

/** 生命周期不可重开；关闭前已排队但未发送的调用也必须被门拒绝。 */
class TranslationClientLifetimeTest {
    @Test fun closedClientCannotDispatchOrDeliverLateResult() {
        val owner = TranslationClientLifetime()
        // 计数同时代表发送和结果交付，两条路径受同一生命周期控制。
        var effects = 0
        assertTrue(owner.whileOpen { effects++ })
        // close 在释放动作之前封闭客户端，后续调用无法重新打开。
        owner.close { effects++ }
        assertFalse(owner.whileOpen { effects++ })
        owner.close { effects++ }
        // 重复 close 既不重复释放远端实例，也不多交付一次结果。
        assertEquals(2, effects)
        assertTrue(owner.isClosed)
    }

    @Test fun closingOneTabDoesNotCloseAnother() {
        val first = TranslationClientLifetime()
        val second = TranslationClientLifetime()
        // 不同 Tab 拥有独立 owner，关闭一个不能撤销另一个的合法请求。
        first.close { }
        assertTrue(second.whileOpen { })
        assertFalse(first.whileOpen { })
    }
}
