package com.leapsea.aibrowser.data.adblock

import com.leapsea.aibrowser.core.AppError
import org.junit.Assert.assertEquals
import org.junit.Test

class CosmeticFilterRuleJsonCodecTest {
    @Test
    fun `decodes site scoped class selectors`() {
        val rules = CosmeticFilterRuleJsonCodec.decode(validRules())

        assertEquals(1, rules.size)
        assertEquals("nodeloc.com", rules.single().topFrameHostSuffix)
        assertEquals(".promotion-feed-item", rules.single().selector)
    }

    @Test(expected = AppError.InvalidInput::class)
    fun `rejects selector declaration injection`() {
        CosmeticFilterRuleJsonCodec.decode(
            validRules().replace(".promotion-feed-item", ".promotion-feed-item{display:block}"),
        )
    }

    @Test(expected = AppError.InvalidInput::class)
    fun `rejects executable or relational selectors`() {
        CosmeticFilterRuleJsonCodec.decode(
            validRules().replace(".promotion-feed-item", "body:has(.promotion-feed-item)"),
        )
    }

    @Test(expected = AppError.InvalidInput::class)
    fun `rejects unknown fields`() {
        CosmeticFilterRuleJsonCodec.decode(
            validRules().replace("\"selector\"", "\"script\":\"alert(1)\",\"selector\""),
        )
    }

    private fun validRules(): String = """
        {
          "schemaVersion":1,
          "rules":[{
            "id":"nodeloc-promotion-feed",
            "topFrameHostSuffix":"nodeloc.com",
            "selector":".promotion-feed-item"
          }]
        }
    """.trimIndent()
}
