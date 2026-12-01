package com.leapsea.aibrowser.data.autobrowse

import com.leapsea.aibrowser.domain.autobrowse.RedEnvelopePageSnapshot
import com.leapsea.aibrowser.domain.autobrowse.RedEnvelopeReplyPolicy
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BuiltInNodeLocAutoBrowseConfigTest {
    @Test
    fun `auto browse asset no longer owns check in scheduling`() {
        val config = JSONObject(assetFile().readText())

        // 旧字段必须整体消失，而不是仅把 enabled 改为 false 后保留隐式调度能力。
        assertTrue(!config.has("dailyCheckIn"))
        // fallback 字符串同样必须消失，确保自动浏览资产没有任何签到重试表达能力。
        assertTrue(!assetFile().readText().contains("fallbackIntervalMs"))
    }

    /**
     * 资源文件只配置 DOM 剩余数和同源 POST 边界，不携带文案规则。
     */
    @Test
    fun `red envelope reply remains declarative bounded and neutral`() {
        val config = JSONObject(assetFile().readText()).getJSONObject("redEnvelopeReply")
        val comments = config.getJSONArray("neutralComments")

        assertTrue(config.getBoolean("enabled"))
        assertEquals(".red-envelope-display", config.getString("envelopeSelector"))
        assertEquals("exhausted", config.getString("exhaustedClass"))
        val policy = RedEnvelopeReplyPolicy()
        // 使用目标主题 106281 的剩余数快照，提示文案不再是 POST 前置条件。
        assertTrue(policy.isClaimable(RedEnvelopePageSnapshot(
            found = true,
            exhausted = false,
            remainingText = "6 / 15",
        )))
        assertTrue(!config.has("statusSelector"))
        assertTrue(!config.has("claimableTextRegexes"))
        assertTrue(!config.has("composerSelector"))
        assertEquals(listOf("谢谢", "好厉害", "支持", "感谢分享"), List(comments.length(), comments::getString))
        assertEquals("/posts", config.getString("postEndpoint"))
        assertTrue(config.getLong("requestTimeoutMs") in 3_000L..30_000L)
        assertTrue(config.getLong("submitSettleDelayMs") >= 1_000L)
        // API 模式不再允许资源配置恢复 DOM 点击提交路径。
        assertTrue(!config.has("topicReplyButtonSelector"))
        assertTrue(!config.has("submitButtonSelector"))
    }

    @Test
    fun `related topic discovery is bounded and targets only new unread list`() {
        val config = JSONObject(assetFile().readText()).getJSONObject("relatedTopics")

        assertTrue(config.getBoolean("enabled"))
        assertEquals(".more-topics__container", config.getString("containerSelector"))
        assertEquals(".more-topics__list", config.getString("listSelector"))
        assertEquals(
            ".topic-list-body .topic-list-item[data-topic-id]",
            config.getString("rowSelector"),
        )
        assertTrue(config.getJSONArray("headingTextRegexes").length() in 1..8)
        assertTrue(config.getInt("maxCandidates") in 1..50)
        assertTrue(config.getInt("maxAppendsPerTopic") in 1..20)
        assertEquals(64, config.getInt("maxQueueSize"))
        assertTrue(config.getString("selectionPrompt").contains("不得生成 URL"))
    }

    @Test
    fun `reading cadence is tolerant non fixed and leaves reporting margin`() {
        val root = JSONObject(assetFile().readText())
        val timing = root.getJSONObject("timing")
        val base = timing.getLong("totalDwellTimeMs")
        val dwellJitter = timing.getLong("dwellTimeJitterMs")
        val minimumWindow = base - dwellJitter
        val maximumWindow = base + dwellJitter
        val minimumScroll = timing.getLong("scrollIntervalMs") -
            timing.getLong("scrollIntervalJitterMs")

        // 单帖阅读约 3 分钟：最短也覆盖两个约 60 秒的批量上报周期，最长不超过 4 分钟，不套用单帖 6 分钟上限。
        assertTrue(minimumWindow >= 120_000L)
        assertTrue(maximumWindow in 180_000L until 240_000L)
        assertTrue(dwellJitter > 0L)
        // 比旧的 4–10 秒节奏更低频，具体毫秒交给 pacing policy 避开整秒。
        assertTrue(minimumScroll >= 9_000L)
        assertTrue(root.getJSONObject("model").getString("postPrompt").contains("不等待末次 JS"))
    }

    private fun assetFile(): File {
        val fromModule = File("src/main/assets/automation/nodeloc_auto_browse_v1.json")
        val fromRepository = File("app/src/main/assets/automation/nodeloc_auto_browse_v1.json")
        return when {
            fromModule.isFile -> fromModule
            fromRepository.isFile -> fromRepository
            else -> error("NodeLoc automation asset not found")
        }
    }
}
