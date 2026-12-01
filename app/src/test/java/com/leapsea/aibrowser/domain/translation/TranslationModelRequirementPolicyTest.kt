package com.leapsea.aibrowser.domain.translation

import org.junit.Assert.assertEquals
import org.junit.Test

/** 锁定源、目标模型的联合检查，避免以后再次只检查目标模型。 */
class TranslationModelRequirementPolicyTest {
    @Test
    fun `Danish page translated to Chinese requires both language models`() {
        // 中文已缓存时只缺丹麦语；模型角色不能改变实际下载集合语义。
        assertEquals(
            setOf("da"),
            TranslationModelRequirementPolicy.missingLanguageTags("da", "zh", setOf("zh")),
        )
        assertEquals(
            setOf("da", "zh"),
            TranslationModelRequirementPolicy.missingLanguageTags("da", "zh", emptySet()),
        )
    }
}
