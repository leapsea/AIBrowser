package com.leapsea.aibrowser.domain.autobrowse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 红包判定只信任结构化的组件状态和剩余数。
 * 站点提示文案不属于领取条件，因此不在策略测试中建模。
 */
class RedEnvelopeReplyPolicyTest {
    private val policy = RedEnvelopeReplyPolicy()

    @Test
    fun `claimable envelope only requires component and positive remaining count`() {
        assertTrue(
            policy.isClaimable(
                RedEnvelopePageSnapshot(
                    found = true,
                    exhausted = false,
                    remainingText = "23 / 100",
                )
            )
        )
        assertTrue(
            policy.isClaimable(RedEnvelopePageSnapshot(true, false, "剩余 3 个"))
        )
        // NodeLoc 的“6 / 15”中首个数字是剩余数，文案变化不再影响判定。
        assertTrue(
            policy.isClaimable(RedEnvelopePageSnapshot(true, false, "6 / 15"))
        )
    }

    @Test
    fun `missing exhausted zero or unreadable envelopes are rejected`() {
        assertFalse(policy.isClaimable(RedEnvelopePageSnapshot(false, false, "23")))
        assertFalse(policy.isClaimable(RedEnvelopePageSnapshot(true, true, "23")))
        assertFalse(policy.isClaimable(RedEnvelopePageSnapshot(true, false, "0 / 100")))
        assertFalse(policy.isClaimable(RedEnvelopePageSnapshot(true, false, "unknown")))
    }

    @Test
    fun `comment selection is stable and restricted to configured whitelist`() {
        val comments = listOf("谢谢", "好厉害", "支持", "感谢分享")
        val first = policy.selectComment(comments, "81464")

        assertTrue(first in comments)
        assertEquals(first, policy.selectComment(comments, "81464"))
    }
}
