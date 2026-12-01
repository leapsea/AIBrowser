package com.leapsea.aibrowser.domain.autobrowse

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RestrictedPageMatcherTest {
    private val matcher = RestrictedPageMatcher(
        listOf(
            "本主题需要\\s*.+?\\s*信任等级才能阅读内容",
            "请提升您的信任等级以访问此内容",
            "this\\s+topic\\s+requires\\s+.+?\\s+trust\\s+level\\s+to\\s+read\\s+(?:the\\s+)?content",
            "please\\s+increase\\s+your\\s+trust\\s+level\\s+to\\s+access\\s+this\\s+content",
        )
    )

    @Test
    fun `matches explicit trust level denial`() {
        assertTrue(matcher.isRestricted("本主题需要 白银 信任等级才能阅读内容。"))
        assertTrue(matcher.isRestricted("请提升您的信任等级以访问此内容。"))
    }

    @Test
    fun `matches actual topic 103744 english denial`() {
        assertTrue(
            matcher.isRestricted(
                "This topic requires Basic User trust level to read the content. " +
                    "Please increase your trust level to access this content."
            )
        )
    }

    @Test
    fun `does not reject readable post that mentions a level`() {
        assertFalse(matcher.isRestricted("活动条件：等级 ≥ 白银会员，正文内容可正常阅读。"))
    }
}
