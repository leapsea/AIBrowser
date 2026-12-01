package com.leapsea.aibrowser.automation.autobrowse

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 锁定页面内 POST 的同源、CSRF、脱敏结果和取消边界。 */
class RedEnvelopePostScriptFactoryTest {
    @Test
    /** 验证浏览器登录态留在同源页面，原生层不自行拼接 Cookie。 */
    fun `start script posts discourse reply with same origin credentials and csrf`() {
        val script = RedEnvelopePostScriptFactory.start(
            requestToken = "7-1",
            endpoint = "/posts",
            topicId = "123",
            comment = "支持",
            timeoutMs = 15_000,
        )

        // Cookie 由 WebView 自动附带；CSRF 只在页面内读取或刷新，不拼进回传结果。
        assertTrue(script.contains("credentials: 'same-origin'"))
        assertTrue(script.contains("body.set('topic_id'"))
        assertTrue(script.contains("body.set('raw'"))
        assertTrue(script.contains("'X-CSRF-Token': csrf"))
        assertTrue(script.contains("fetch('/session/csrf'"))
        assertTrue(script.contains("target.pathname !== '/posts'"))
        assertFalse(script.contains("document.cookie"))
    }

    @Test
    /** 403 只允许一次 token 刷新重试，避免权限失败形成循环发帖。 */
    fun `start script retries only a 403 after refreshing csrf`() {
        val script = RedEnvelopePostScriptFactory.start("1", "/posts", "9", "谢谢", 5_000)

        assertTrue(script.contains("response.status === 403"))
        assertTrue(script.contains("post(await readCsrf(true))"))
        assertEquals(2, Regex("await post\\(").findAll(script).count())
    }

    @Test
    /** 解码器忽略额外字段，确保敏感值即使误入邮箱也不会进入领域状态。 */
    fun `result codec exposes only pending or bounded completion metadata`() {
        val pendingRaw = JSONObject.quote("{\"pending\":true}")
        val completedRaw = JSONObject.quote(
            "{\"pending\":false,\"success\":true,\"httpStatus\":200," +
                "\"code\":\"OK\",\"csrf\":\"must-not-cross\"}",
        )

        // csrf 是刻意加入的未知字段，完成对象中不得出现它。
        assertEquals(RedEnvelopePostPollResult.Pending, RedEnvelopePostScriptFactory.decode(pendingRaw))
        assertEquals(
            RedEnvelopePostPollResult.Completed(true, 200, "OK"),
            RedEnvelopePostScriptFactory.decode(completedRaw),
        )
    }
}
