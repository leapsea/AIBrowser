package com.leapsea.aibrowser.automation.checkin

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 策略测试锁定的是实际存储边界，而不是标签管理界面的 group 概念。
 * 若 WebView 不支持 MULTI_PROFILE，两个逻辑 group 必须映射为相同互斥键。
 */
class GroupProfileBoundaryKeyPolicyTest {
    @Test
    fun `supported runtime preserves independent group identities`() {
        val policy = GroupProfileBoundaryKeyPolicy(multiProfileSupported = true)

        // 独立 Profile 可安全并行，因此不得错误收敛为全局串行。
        assertEquals("group-a", policy.resolve("group-a"))
        assertEquals("group-b", policy.resolve("group-b"))
    }

    @Test
    fun `unsupported runtime maps every group to shared system profile`() {
        val policy = GroupProfileBoundaryKeyPolicy(multiProfileSupported = false)

        // bind 为 no-op 时 CookieManager 是系统单例，逻辑 group 名不能伪造隔离。
        assertEquals(policy.resolve("group-a"), policy.resolve("group-b"))
        assertEquals(GroupProfileBoundaryKeyPolicy.SHARED_SYSTEM_PROFILE_KEY, policy.resolve("group-a"))
    }
}
