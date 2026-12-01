package com.leapsea.aibrowser.data.adblock

import com.leapsea.aibrowser.core.AppError
import com.leapsea.aibrowser.domain.adblock.NetworkFilterAction
import org.junit.Assert.assertEquals
import org.junit.Test

class NetworkFilterRuleJsonCodecTest {
    @Test
    fun `decodes bounded declarative host rules`() {
        val rules = NetworkFilterRuleJsonCodec.decode(validRules())

        assertEquals(2, rules.size)
        assertEquals(NetworkFilterAction.BLOCK, rules[0].action)
        assertEquals("ads.example", rules[0].requestHostSuffix)
        assertEquals(NetworkFilterAction.ALLOW, rules[1].action)
    }

    @Test(expected = AppError.InvalidInput::class)
    fun `rejects unknown fields`() {
        NetworkFilterRuleJsonCodec.decode(validRules().replace("\"action\":\"block\"", "\"action\":\"block\",\"script\":\"x\""))
    }

    @Test(expected = AppError.InvalidInput::class)
    fun `rejects lookalike malformed hosts`() {
        NetworkFilterRuleJsonCodec.decode(validRules().replace("ads.example", "ads..example"))
    }

    @Test(expected = AppError.InvalidInput::class)
    fun `rejects duplicate ids`() {
        NetworkFilterRuleJsonCodec.decode(validRules().replace("site-allow", "ads"))
    }

    @Test(expected = AppError.InvalidInput::class)
    fun `rejects executable action`() {
        NetworkFilterRuleJsonCodec.decode(validRules().replace("\"block\"", "\"javascript\""))
    }

    private fun validRules(): String = """
        {
          "schemaVersion":1,
          "rules":[
            {"id":"ads","action":"block","requestHostSuffix":"ads.example"},
            {"id":"site-allow","action":"allow","requestHostSuffix":"static.example"}
          ]
        }
    """.trimIndent()
}
