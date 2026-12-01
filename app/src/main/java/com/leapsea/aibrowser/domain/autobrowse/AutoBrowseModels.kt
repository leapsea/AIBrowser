package com.leapsea.aibrowser.domain.autobrowse

/**
 * 自动浏览域模型集合。
 *
 * 这些模型全部保持不可变约束，作为站点配置、导航观察、候选检索和状态下发的
 * 中间结构，避免在执行层直接依赖可变对象带来的并发副作用。
 */
data class TopicSelectors(
    val row: String,
    val link: String,
    val title: String,
    val excerpt: String,
    val category: String,
    val replies: String,
    val topicIdAttribute: String,
    val unseenClass: String,
    val restrictedRowSelectors: List<String>,
)

data class TopicConstraints(
    val allowedHosts: Set<String>,
    val topicUrlRegex: String,
    val minTitleLength: Int,
    val excludedTitleRegexes: List<String>,
    val excludedCategorySlugs: Set<String>,
    val restrictedPageTextRegexes: List<String>,
)

data class AutoBrowseTiming(
    /** 每个话题阅读窗口的中心值；实际时长由节奏策略加入抖动后生成。 */
    val totalDwellTimeMs: Long,
    /** 避免把服务端的单帖上限误解为本地的固定停留公式。 */
    val dwellTimeJitterMs: Long,
    val scrollIntervalMs: Long,
    val scrollIntervalJitterMs: Long,
    val scrollViewportRatio: Double,
    val listReloadIntervalMs: Long,
    val listReadyDelayMs: Long,
    val topicReadyDelayMs: Long,
    val restrictedExitDelayMs: Long,
    val maxCandidates: Int,
    val maxTopicsPerCycle: Int,
)

data class RedEnvelopeReplyConfig(
    val enabled: Boolean,
    val envelopeSelector: String,
    val exhaustedClass: String,
    val remainingValueSelector: String,
    /** 必须是当前站点的固定同源 Discourse 创建回复路径。 */
    val postEndpoint: String,
    val neutralComments: List<String>,
    val requestTimeoutMs: Long,
    val submitSettleDelayMs: Long,
)

data class RelatedTopicDiscoveryConfig(
    val enabled: Boolean,
    val containerSelector: String,
    val listSelector: String,
    val rowSelector: String,
    val headingSelector: String,
    val headingTextRegexes: List<String>,
    val maxCandidates: Int,
    val maxAppendsPerTopic: Int,
    val maxQueueSize: Int,
    val selectionPrompt: String,
)

data class TopicRankerConfig(
    val modelType: String,
    val version: Int,
    val selectionPrompt: String,
    val postPrompt: String,
    val bias: Double,
    val weights: Map<String, Double>,
)

data class SiteAutoBrowseConfig(
    val schemaVersion: Int,
    val siteId: String,
    val listUrl: String,
    val selectors: TopicSelectors,
    val constraints: TopicConstraints,
    val timing: AutoBrowseTiming,
    val redEnvelopeReply: RedEnvelopeReplyConfig,
    val relatedTopics: RelatedTopicDiscoveryConfig,
    val model: TopicRankerConfig,
)

data class TopicCandidate(
    val id: String,
    val title: String,
    val url: String,
    val excerpt: String,
    val categorySlug: String,
    val replyCount: Int,
    val unseen: Boolean,
    val sourceIndex: Int,
    val accessRestricted: Boolean = false,
)

data class RankedTopic(
    val topic: TopicCandidate,
    val score: Double,
)

data class TopicExtractionRequest(
    val prompt: String,
    val config: SiteAutoBrowseConfig,
    val candidates: List<TopicCandidate>,
    val visitedTopicIds: Set<String>,
)

interface TopicExtractionModel {
    /**
     * 主题重排入口，输入站点约束和候选列表，输出按评分排序结果。
     */
    fun rank(request: TopicExtractionRequest): List<RankedTopic>
}

interface SiteAutoBrowseConfigProvider {
    /**
     * 在当前进程内加载站点配置信息：
     * - 配置读取失败时由上层负责兜底与状态上报；
     * - 加载成功后不做二次改写，由调用方完成兼容策略处理。
     */
    fun load(siteId: String): SiteAutoBrowseConfig
}

enum class AutoBrowseStatus {
    STOPPED,
    LOADING_LIST,
    EXTRACTING_LIST,
    LOADING_TOPIC,
    CHECKING_ACCESS,
    READING_TOPIC,
    WAITING_FOR_LIST_RELOAD,
    FAILED,
}

/**
 * 与展示无关的稳定自动浏览状态载荷。
 *
 * 自动化与领域层只发出状态码及其数据，由 Android 界面与前台服务代码转换为当前语言的字符串资源。
 */
sealed interface AutoBrowseMessage {
    data object Idle : AutoBrowseMessage
    data class OpeningList(val url: String) : AutoBrowseMessage
    data object WaitingForListReady : AutoBrowseMessage
    data object CheckingTopicAccess : AutoBrowseMessage
    data object UnsupportedPage : AutoBrowseMessage
    data object LeftAllowedHost : AutoBrowseMessage
    data object LoginRequired : AutoBrowseMessage
    data object BrowserClosed : AutoBrowseMessage
    data class ExtractionSummary(
        val candidateCount: Int,
        val prefilteredRestrictedCount: Int,
        val selectedCount: Int,
    ) : AutoBrowseMessage
    data object NoReadableTopics : AutoBrowseMessage
    data object ExtractionFailed : AutoBrowseMessage
    data class SkippedRestrictedTopic(val title: String) : AutoBrowseMessage
    data class ReadingTopic(val title: String, val seconds: Long) : AutoBrowseMessage
    data object TopicFinished : AutoBrowseMessage
    data object CandidateListExhausted : AutoBrowseMessage
    data object ListReloadDue : AutoBrowseMessage
    data class OpeningTopic(val title: String) : AutoBrowseMessage
    data class WaitingToReload(val reason: ReloadReason, val seconds: Long) : AutoBrowseMessage
    data object ReloadingList : AutoBrowseMessage
    data object ConfigurationUnavailable : AutoBrowseMessage
    data object UserStopped : AutoBrowseMessage
    data object StoppedFromNotification : AutoBrowseMessage
    data object TabClosed : AutoBrowseMessage
    data object NetworkUnavailable : AutoBrowseMessage
}

enum class ReloadReason {
    NO_READABLE_TOPICS,
    CANDIDATE_LIST_EXHAUSTED,
    LIST_RELOAD_DUE,
}

data class AutoBrowseState(
    val active: Boolean = false,
    val tabId: String? = null,
    val siteId: String? = null,
    /** 会话起点只在当前进程内使用，绝不能由 wall clock 或持久化状态恢复。 */
    val startedAtMonotonicNanos: Long? = null,
    val status: AutoBrowseStatus = AutoBrowseStatus.STOPPED,
    val message: AutoBrowseMessage = AutoBrowseMessage.Idle,
    val currentTopicId: String? = null,
    val currentTopicTitle: String? = null,
    /** 当前帖子阅读阶段的单调时钟截止点；非 READING_TOPIC 阶段必须为 null。 */
    val currentTopicDeadlineMonotonicNanos: Long? = null,
    val visitedCount: Int = 0,
    val restrictedCount: Int = 0,
    /** 仅代表本次会话中 POST /posts 已返回有效帖子 ID 的主题数，不表示红包最终到账。 */
    val redEnvelopeReplyCount: Int = 0,
    /** 红包回复授权是会话级选项，停止自动浏览时必须回到关闭状态。 */
    val redEnvelopeReplyEnabled: Boolean = false,
    val upcomingTopics: List<AutoBrowseQueueItem> = emptyList(),
    val updatedAtEpochMs: Long = System.currentTimeMillis(),
)

/** 仅供进程内 UI 查看的最小队列快照；刻意不携带 URL 和页面内容。 */
data class AutoBrowseQueueItem(
    val topicId: String,
    val title: String,
)
