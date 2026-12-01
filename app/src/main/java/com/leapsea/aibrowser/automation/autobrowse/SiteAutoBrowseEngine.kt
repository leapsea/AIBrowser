package com.leapsea.aibrowser.automation.autobrowse

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.webkit.WebView
import com.leapsea.aibrowser.automation.checkin.GroupAutomationBoundary
import com.leapsea.aibrowser.core.AppLogger
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseState
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseMessage
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseQueueItem
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseReadingPacingPolicy
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseStatus
import com.leapsea.aibrowser.domain.autobrowse.SiteAutoBrowseConfig
import com.leapsea.aibrowser.domain.autobrowse.SiteAutoBrowseConfigProvider
import com.leapsea.aibrowser.domain.autobrowse.RestrictedPageMatcher
import com.leapsea.aibrowser.domain.autobrowse.ReloadReason
import com.leapsea.aibrowser.domain.autobrowse.RedEnvelopePageSnapshot
import com.leapsea.aibrowser.domain.autobrowse.RedEnvelopeReplyPolicy
import com.leapsea.aibrowser.domain.autobrowse.RankedTopic
import com.leapsea.aibrowser.domain.autobrowse.RelatedTopicQueuePlanner
import com.leapsea.aibrowser.domain.autobrowse.TopicCandidate
import com.leapsea.aibrowser.domain.autobrowse.TopicExtractionModel
import com.leapsea.aibrowser.domain.autobrowse.TopicExtractionRequest
import com.leapsea.aibrowser.domain.autobrowse.TopicQueueMergePolicy
import com.leapsea.aibrowser.domain.autobrowse.TopicReplyHistory
import com.leapsea.aibrowser.domain.autobrowse.TopicPageNavigationPolicy
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.ArrayDeque

/**
 * 驱动单一 WebView 的自动浏览引擎。
 *
 * 职责边界：
 * 1. 从指定站点配置拉取规则，构建可复用主题候选队列；
 * 2. 仅基于当前 tabId / groupId 做会话隔离，不共享状态；
 * 3. 在列表页与主题页之间维护主题生命周期（访问、检查、阅读、切换）；
 * 4. 执行访问与互动前置校验（host 与主题规则）；
 * 5. 以快照化状态回写给 coordinator，避免 UI 与引擎直接耦合。
 *
 * 设计约束：
 * - WebView 回调有重入和时序抖动，所有会话状态使用 generation 标记做幂等保护。
 * - 主题读取/回复动作会触发副作用，必须在页面导航归属确认后执行。
 * - 限制重试与重新排队行为，避免重复回复或重复曝光同一主题。
 * - 站点规则可更新但历史已开始主题的权限边界不变，确保阅读意图不被外部修改反转。
 */
class SiteAutoBrowseEngine(
    private val configProvider: SiteAutoBrowseConfigProvider,
    private val extractionModel: TopicExtractionModel,
    private val coordinator: AutoBrowseCoordinator,
    private val topicReplyHistory: TopicReplyHistory,
    private val groupAutomationBoundary: GroupAutomationBoundary,
    private val boundaryGroupKey: (String) -> String,
    private val taskTabWebViewProvider: (String) -> WebView?,
) : AutoBrowseCoordinator.Listener {
    private val handler = Handler(Looper.getMainLooper())
    private val topicQueueMergePolicy = TopicQueueMergePolicy()
    private val readingPacingPolicy = AutoBrowseReadingPacingPolicy()
    private val relatedTopicQueuePlanner = RelatedTopicQueuePlanner(extractionModel, topicQueueMergePolicy)
    private val queue = ArrayDeque<TopicCandidate>()
    private val visitedTopicIds = linkedSetOf<String>()
    private val restrictedTopicIds = linkedSetOf<String>()

    private var running = false
    private var tabId: String? = null
    private var groupId: String? = null
    private var boundaryGroupId: String? = null
    private var boundWebView: WebView? = null
    private var config: SiteAutoBrowseConfig? = null
    private var currentTopic: TopicCandidate? = null
    // 用户手动选中的帖子可继续阅读和扩充相关推荐，但不能继承自动主题的公开回复权限。
    private var currentTopicUserSelected = false
    // 每次主题身份变化都递增；异步 WebView 回调只能完成创建它时的那一代主题。
    private var currentTopicGeneration = 0L
    private var lastListLoadedElapsedMs = 0L
    // 用户授权只在当前自动浏览会话有效；不写入站点配置或持久化偏好。
    private var redEnvelopeReplyEnabled = false
    // 页面内 fetch 由 token 标识；切页、截止、停止或撤销授权时可精确中止当前请求。
    private var activeRedEnvelopePostToken: String? = null
    private var activeRedEnvelopePostView: WebView? = null
    private var redEnvelopePostSequence = 0L

    /**
     * 引擎的运行时状态仅存在于内存：
     * - running 控制回调接收门；
     * - currentTopicGeneration 区分过期导航；
     * - currentTopic 与 queue 构成当前会话快照；
     * - config 持有当前站点配置副本，避免运行时读取文件系统。
     */
    init {
        coordinator.addListener(this)
    }

    fun start(
        tabId: String,
        groupId: String,
        webView: WebView,
        redEnvelopeReplyEnabled: Boolean,
        siteId: String = SITE_NODELOC,
    ) {
        // 每次启动都先回收旧会话，避免同一 tab 在多次开启时遗留 stale 页面状态。
        stopInternal()
        val loaded = runCatching { configProvider.load(siteId) }
            .getOrElse {
                coordinator.stop(AutoBrowseMessage.ConfigurationUnavailable, failed = true)
                return
            }
        running = true
        this.tabId = tabId
        // groupId 是通用安全边界和 WebView Profile 的共同身份，不能用 tabId 替代。
        this.groupId = groupId
        // 不支持 MULTI_PROFILE 时不同 group 会解析为同一共享系统 Profile 边界。
        boundaryGroupId = boundaryGroupKey(groupId)
        boundWebView = webView
        config = loaded
        this.redEnvelopeReplyEnabled = redEnvelopeReplyEnabled
        queue.clear()
        visitedTopicIds.clear()
        restrictedTopicIds.clear()
        currentTopic = null
        coordinator.start(
            tabId = tabId,
            siteId = siteId,
            message = AutoBrowseMessage.OpeningList(loaded.listUrl),
            redEnvelopeReplyEnabled = redEnvelopeReplyEnabled,
        )
        navigateToList(0)
    }

    fun stop(message: AutoBrowseMessage = AutoBrowseMessage.UserStopped) {
        stopInternal()
        coordinator.stop(message)
    }

    fun onPageStarted(pageTabId: String) {
        if (!running || pageTabId != tabId) return
        cancelActiveRedEnvelopePost()
        handler.removeCallbacksAndMessages(null)
    }

    /** renderer 重建后更换任务页实例，新页的加载回调将继续驱动当前会话。 */
    fun onTaskWebViewAvailable(pageTabId: String, webView: WebView) {
        if (!running || pageTabId != tabId || boundWebView === webView) return
        cancelActiveRedEnvelopePost()
        handler.removeCallbacksAndMessages(null)
        boundWebView = webView
    }

    fun onPageFinished(pageTabId: String, pageWebView: WebView, url: String) {
        handleObservedPage(pageTabId, pageWebView, url)
    }

    /**
     * Discourse/Vue 等 SPA 可能只更新 History，不派发完整页面完成事件。URL 一旦切换到
     * 另一主题就立即重绑当前任务，防止旧主题的延时回调被取消后无人恢复状态机。
     */
    fun onPageLocationChanged(pageTabId: String, pageWebView: WebView, url: String) {
        val activeConfig = config ?: return
        if (!running || pageTabId != tabId || pageWebView !== taskTabWebView()) return
        val uri = runCatching { URI(url) }.getOrNull()
        val observation = uri
            ?.takeIf { isTopicUrl(it.path.orEmpty(), activeConfig) }
            ?.let { TopicPageNavigationPolicy.observe(it.path.orEmpty(), currentTopic?.id) }
        // 同一主题的 post-number/hash/history 更新不应重新开始整轮阅读计时。
        if (observation?.userSelected == false &&
            coordinator.currentState().status in setOf(
                AutoBrowseStatus.CHECKING_ACCESS,
                AutoBrowseStatus.READING_TOPIC,
            )
        ) {
            return
        }
        handleObservedPage(pageTabId, pageWebView, url)
    }

    private fun handleObservedPage(pageTabId: String, pageWebView: WebView, url: String) {
        val activeConfig = config ?: return
        if (!running || pageTabId != tabId || pageWebView !== taskTabWebView()) return
        val uri = runCatching { URI(url) }.getOrNull()
        if (uri?.host?.lowercase() !in activeConfig.constraints.allowedHosts) {
            fail(AutoBrowseMessage.LeftAllowedHost)
            return
        }
        // 对列表态、主题态、受限态分别走独立分支，确保错误信息可回溯到具体判定点。
        when {
            uri?.path?.startsWith("/login") == true -> fail(AutoBrowseMessage.LoginRequired)
            isListUrl(url, activeConfig) -> {
                cancelActiveRedEnvelopePost()
                handler.removeCallbacksAndMessages(null)
                resumeFromObservedList(activeConfig)
            }
            isTopicUrl(uri?.path.orEmpty(), activeConfig) -> {
                cancelActiveRedEnvelopePost()
                handler.removeCallbacksAndMessages(null)
                if (!bindObservedTopic(uri?.path.orEmpty(), url, pageWebView.title.orEmpty())) {
                    fail(AutoBrowseMessage.UnsupportedPage)
                    return
                }
                coordinator.update(
                    AutoBrowseStatus.CHECKING_ACCESS,
                    AutoBrowseMessage.CheckingTopicAccess,
                    currentTopicId = currentTopic?.id,
                    currentTopicTitle = currentTopic?.title,
                )
                handler.postDelayed(::probeTopicAccess, activeConfig.timing.topicReadyDelayMs)
            }
            else -> fail(AutoBrowseMessage.UnsupportedPage)
        }
    }

    private fun resumeFromObservedList(activeConfig: SiteAutoBrowseConfig) {
        val interrupted = currentTopic
        if (interrupted != null && !currentTopicUserSelected) requeueInterruptedTopic(interrupted)
        currentTopic = null
        currentTopicUserSelected = false
        currentTopicGeneration += 1
        publishQueueSnapshot()
        // 返回列表同样是帖子安全边界；先释放同 group 临界区，再恢复列表提取。
        leaveTopicAtSafeBoundary {
            if (!running) return@leaveTopicAtSafeBoundary
            lastListLoadedElapsedMs = SystemClock.elapsedRealtime()
            coordinator.update(AutoBrowseStatus.EXTRACTING_LIST, AutoBrowseMessage.WaitingForListReady)
            handler.postDelayed(::extractAndRankTopics, activeConfig.timing.listReadyDelayMs)
        }
    }

    private fun bindObservedTopic(path: String, url: String, pageTitle: String): Boolean {
        val previous = currentTopic
        val observation = TopicPageNavigationPolicy.observe(path, previous?.id) ?: return false
        val title = pageTitle.trim().ifBlank { url }
        // 用户手动切换主题时，优先保留当前上下文再重建状态，防止历史主题状态被错误继承。
        if (!observation.userSelected) {
            if (currentTopicUserSelected && previous != null && previous.title != title) {
                currentTopic = previous.copy(title = title, url = url)
            }
            return previous != null
        }

        if (previous != null && !currentTopicUserSelected) requeueInterruptedTopic(previous)
        removeQueuedTopic(observation.topicId)
        currentTopic = TopicCandidate(
            id = observation.topicId,
            title = title,
            url = url,
            excerpt = "",
            categorySlug = "",
            replyCount = 0,
            unseen = false,
            sourceIndex = Int.MAX_VALUE,
        )
        currentTopicUserSelected = true
        currentTopicGeneration += 1
        publishQueueSnapshot()
        AppLogger.info("Auto-browse adopted user-selected topic ${observation.topicId}")
        return true
    }

    private fun requeueInterruptedTopic(topic: TopicCandidate) {
        if (topic.id in visitedTopicIds || topic.id in restrictedTopicIds || queue.any { it.id == topic.id }) return
        queue.addFirst(topic)
    }

    private fun removeQueuedTopic(topicId: String) {
        if (queue.none { it.id == topicId }) return
        val remaining = queue.filterNot { it.id == topicId }
        queue.clear()
        queue.addAll(remaining)
    }

    fun destroy() {
        stopInternal()
        if (coordinator.currentState().active) coordinator.stop(AutoBrowseMessage.BrowserClosed)
        coordinator.removeListener(this)
    }

    override fun onAutoBrowseStateChanged(state: AutoBrowseState) {
        if (running && !state.active) {
            stopInternal()
            return
        }
        // Coordinator 是 UI 和引擎间唯一的会话状态通道，允许用户在阅读中立即撤销授权。
        if (running && state.tabId == tabId) {
            redEnvelopeReplyEnabled = state.redEnvelopeReplyEnabled
            if (!redEnvelopeReplyEnabled) cancelActiveRedEnvelopePost()
        }
    }

    /**
     * 每次执行页面动作都按任务 tabId 重新取 WebView，不使用当前选中 Tab。
     * 同时校验启动时实例，避免 Tab 跨分组重建后继续操作新 Profile 的页面。
     */
    private fun taskTabWebView(): WebView? {
        val taskTabId = tabId ?: return null
        if (boundWebView == null) return null
        return taskTabWebViewProvider(taskTabId)?.takeIf { it === boundWebView }
    }

    private fun extractAndRankTopics() {
        val view = taskTabWebView() ?: return
        val activeConfig = config ?: return
        if (!running) return
        // 抓取候选主题后会先执行文本特征计算，再由模型排序；任何阶段失败均回退到统一失败事件。
        view.evaluateJavascript(buildExtractionScript(activeConfig)) { raw ->
            if (!running) return@evaluateJavascript
            runCatching { parseCandidates(raw) }
                .onSuccess { candidates ->
                    val prefilteredRestrictedCount = candidates.count(TopicCandidate::accessRestricted)
                    val ranked = extractionModel.rank(
                        TopicExtractionRequest(
                            prompt = activeConfig.model.selectionPrompt,
                            config = activeConfig,
                            candidates = candidates,
                            visitedTopicIds = visitedTopicIds + restrictedTopicIds,
                        )
                    )
                    val appendedCount = appendRankedTopics(
                        rankedTopics = ranked,
                        maxAppends = activeConfig.timing.maxTopicsPerCycle,
                    )
                    AppLogger.info(
                        "Auto-browse extracted ${candidates.size} candidates; " +
                            "$prefilteredRestrictedCount restricted; $appendedCount appended; " +
                            "${queue.size} queued"
                    )
                    coordinator.update(
                        AutoBrowseStatus.EXTRACTING_LIST,
                        AutoBrowseMessage.ExtractionSummary(
                            candidateCount = candidates.size,
                            prefilteredRestrictedCount = prefilteredRestrictedCount,
                            selectedCount = appendedCount,
                        ),
                    )
                    if (queue.isEmpty()) scheduleListReload(ReloadReason.NO_READABLE_TOPICS) else visitNextTopic()
                }
                .onFailure { fail(AutoBrowseMessage.ExtractionFailed) }
        }
    }

    private fun probeTopicAccess() {
        val view = taskTabWebView() ?: return
        val activeConfig = config ?: return
        if (!running) return
        val generation = currentTopicGeneration
        view.evaluateJavascript(
            "(function(){return (document.body && document.body.innerText || '').slice(0,12000);})();"
        ) { raw ->
            if (!isCurrentTopicGeneration(generation)) return@evaluateJavascript
            val pageText = decodeJavascriptString(raw)
            val restricted = RestrictedPageMatcher(
                activeConfig.constraints.restrictedPageTextRegexes
            ).isRestricted(pageText)
            if (restricted) {
                currentTopic?.id?.let(restrictedTopicIds::add)
                coordinator.update(
                    AutoBrowseStatus.LOADING_TOPIC,
                    AutoBrowseMessage.SkippedRestrictedTopic(currentTopic?.title.orEmpty()),
                    restrictedCount = restrictedTopicIds.size,
                )
                handler.postDelayed(
                    // 受限页仍是已开始的帖子任务，要到退出延迟结束才释放边界。
                    { leaveTopicAtSafeBoundary(::visitNextTopic) },
                    activeConfig.timing.restrictedExitDelayMs,
                )
            } else {
                beginReadingTopic()
            }
        }
    }

    private fun beginReadingTopic() {
        val activeConfig = config ?: return
        val topic = currentTopic ?: return
        val generation = currentTopicGeneration
        val readingWindowMs = readingPacingPolicy.topicReadingWindowMs(activeConfig.timing)
        coordinator.beginTopicReading(
            topicId = topic.id,
            title = topic.title,
            dwellTimeMs = readingWindowMs,
        )
        // 阅读滚动、相关推荐提取和红包处理是同一帖子停留窗口内的并行分支。
        // 任一分支都不得延长停留时间；截止点到达后由 generation 作废迟到回调。
        discoverAndAppendRelatedTopics(generation) {}
        processRedEnvelopeReply(generation) {}
        scheduleNextScroll(activeConfig)
        // 不等待任何末次 JS 或站点上报回调；迟到/失败不得卡住换帖。
        handler.postDelayed(::finishCurrentTopic, readingWindowMs)
    }

    private fun scrollOnce() {
        val view = taskTabWebView() ?: return
        val activeConfig = config ?: return
        if (!running || coordinator.currentState().status != AutoBrowseStatus.READING_TOPIC) return
        val ratio = activeConfig.timing.scrollViewportRatio
        view.evaluateJavascript(
            """
            (function() {
              const root = document.scrollingElement || document.documentElement;
              const atBottom = root.scrollTop + window.innerHeight >= root.scrollHeight - 80;
              const step = Math.max(320, window.innerHeight * $ratio);
              // 同步赋值不依赖合成器动画，WebView 处于后台时仍可执行。
              root.scrollTop = atBottom ? 0 : Math.min(root.scrollTop + step, root.scrollHeight);
              return JSON.stringify({ top: root.scrollTop, height: root.scrollHeight });
            })();
            """.trimIndent(),
            null,
        )
        scheduleNextScroll(activeConfig)
    }

    private fun scheduleNextScroll(config: SiteAutoBrowseConfig) {
        val delay = readingPacingPolicy.nextScrollDelayMs(config.timing)
        handler.postDelayed(::scrollOnce, delay)
    }

    private fun finishCurrentTopic() {
        if (!running) return
        cancelActiveRedEnvelopePost()
        handler.removeCallbacksAndMessages(null)
        // 停留截止点是切换帖子的唯一时间边界，不等待并行 DOM/模型分支收尾。
        currentTopicGeneration += 1
        completeCurrentTopic()
    }

    private fun isCurrentTopicGeneration(generation: Long): Boolean =
        running && currentTopic != null && currentTopicGeneration == generation

    private fun completeCurrentTopic() {
        if (!running) return
        currentTopic?.id?.let(visitedTopicIds::add)
        coordinator.update(
            AutoBrowseStatus.LOADING_TOPIC,
            AutoBrowseMessage.TopicFinished,
            visitedCount = visitedTopicIds.size,
        )
        // 停留时间已结束；先在 group 安全边界释放排队动作，再访问下一帖。
        leaveTopicAtSafeBoundary(::visitNextTopic)
    }

    private fun discoverAndAppendRelatedTopics(generation: Long, continuation: () -> Unit) {
        val view = taskTabWebView() ?: return continuation()
        val activeConfig = config ?: return continuation()
        val topic = currentTopic ?: return continuation()
        val relatedConfig = activeConfig.relatedTopics
        if (!relatedConfig.enabled) return continuation()

        view.evaluateJavascript(buildRelatedTopicExtractionScript(activeConfig)) { raw ->
            if (!canContinueTopicAction(topic.id, generation)) return@evaluateJavascript
            runCatching { parseCandidates(raw) }
                .onSuccess { candidates ->
                    val additions = relatedTopicQueuePlanner.plan(
                        config = activeConfig,
                        candidates = candidates,
                        queuedTopics = queue,
                        visitedTopicIds = visitedTopicIds,
                        restrictedTopicIds = restrictedTopicIds,
                        currentTopicId = topic.id,
                    )
                    additions.forEach(queue::addLast)
                    publishQueueSnapshot()
                    AppLogger.info(
                        "Related-topic model evaluated ${candidates.size} candidates; " +
                            "${additions.size} appended; ${queue.size} queued"
                    )
                }
                .onFailure { error -> AppLogger.error("Unable to enrich auto-browse queue", error) }
            continuation()
        }
    }

    private fun appendRankedTopics(rankedTopics: List<RankedTopic>, maxAppends: Int): Int {
        val activeConfig = config ?: return 0
        val blockedIds = visitedTopicIds + restrictedTopicIds + setOfNotNull(currentTopic?.id)
        val additions = topicQueueMergePolicy.selectForAppend(
            rankedTopics = rankedTopics,
            queuedTopics = queue,
            blockedTopicIds = blockedIds,
            maxAppends = maxAppends,
            maxQueueSize = activeConfig.relatedTopics.maxQueueSize,
        )
        additions.forEach(queue::addLast)
        publishQueueSnapshot()
        return additions.size
    }

    /**
     * 红包处理与阅读、相关推荐提取并行，不改变阅读队列顺序和停留时长。
     * DOM 只需确认组件未耗尽且剩余数量大于 0，不依赖可变的提示文案。
     * URL 占位发生在 POST 之前，以“宁可漏掉一次，也不重复发帖”为不确定结果策略。
     * 成功结果写入已回复集合；明确失败才释放占位并允许后续重试。
     * 所有集合随 App 进程销毁，不会写入用户偏好、数据库或缓存文件。
     */
    private fun processRedEnvelopeReply(generation: Long, continuation: () -> Unit) {
        val view = taskTabWebView() ?: return continuation()
        val activeConfig = config ?: return continuation()
        val replyConfig = activeConfig.redEnvelopeReply
        val topic = currentTopic ?: return continuation()
        // 用户手动打开的帖子不属于模型选中的公开写入目标，只保留只读浏览能力。
        if (currentTopicUserSelected) return continuation()
        if (!replyConfig.enabled || !redEnvelopeReplyEnabled) return continuation()

        view.evaluateJavascript(buildRedEnvelopeInspectionScript(activeConfig)) { raw ->
            if (!canContinueRedEnvelopeReply(topic.id, generation)) return@evaluateJavascript continuation()
            val snapshot = parseRedEnvelopeSnapshot(raw) ?: return@evaluateJavascript continuation()
            val policy = RedEnvelopeReplyPolicy()
            if (!policy.isClaimable(snapshot)) return@evaluateJavascript continuation()

            // 进程内先预留 URL，防止 WebView 重入对同一主题并发提交。
            if (!topicReplyHistory.tryBegin(topic.url)) {
                return@evaluateJavascript continuation()
            }
            val comment = policy.selectComment(replyConfig.neutralComments, topic.id)
            postRedEnvelopeReply(activeConfig, topic.id, topic.url, generation, comment, continuation)
        }
    }

    /**
     * 回复请求在当前页面上下文发起，沿用 WebView 的同源 Cookie 与 CSRF，但不操作编辑器 DOM。
     * Kotlin 只保存一次性 token 并轮询脱敏状态；评论、Cookie、token 和响应正文均留在页面内。
     */
    private fun postRedEnvelopeReply(
        activeConfig: SiteAutoBrowseConfig,
        topicId: String,
        topicUrl: String,
        generation: Long,
        comment: String,
        continuation: () -> Unit,
    ) {
        if (!canContinueRedEnvelopeReply(topicId, generation)) {
            topicReplyHistory.markFailed(topicUrl)
            return continuation()
        }
        val view = taskTabWebView()
        if (view == null) {
            topicReplyHistory.markFailed(topicUrl)
            return continuation()
        }
        // generation 与单调序号组合后只在当前 document 内唯一，不依赖可持久化随机标识。
        val requestToken = "${generation}-${++redEnvelopePostSequence}"
        activeRedEnvelopePostToken = requestToken
        activeRedEnvelopePostView = view
        view.evaluateJavascript(
            RedEnvelopePostScriptFactory.start(
                requestToken = requestToken,
                endpoint = activeConfig.redEnvelopeReply.postEndpoint,
                topicId = topicId,
                comment = comment,
                timeoutMs = activeConfig.redEnvelopeReply.requestTimeoutMs,
            ),
        ) { raw ->
            if (raw != "true") {
                // 脚本未启动 fetch，没有产生服务端副作用，可安全重试。
                topicReplyHistory.markFailed(topicUrl)
                cancelActiveRedEnvelopePost(requestToken)
                return@evaluateJavascript continuation()
            }
            if (!canContinueRedEnvelopeReply(topicId, generation)) {
                // fetch 已启动但页面归属改变，结果不确定时保留内存占位。
                cancelActiveRedEnvelopePost(requestToken)
                return@evaluateJavascript continuation()
            }
            pollRedEnvelopePost(
                activeConfig = activeConfig,
                topicId = topicId,
                topicUrl = topicUrl,
                generation = generation,
                requestToken = requestToken,
                deadlineElapsedMs = SystemClock.elapsedRealtime() +
                    activeConfig.redEnvelopeReply.requestTimeoutMs + RED_ENVELOPE_POST_RESULT_GRACE_MS,
                continuation = continuation,
            )
        }
    }

    /**
     * evaluateJavascript 不会等待 Promise，因此用页面内邮箱轮询 fetch 结果。
     * 截止时间略大于 AbortController 超时，只为接收最终 TIMEOUT，不会延长主题阅读窗口。
     */
    private fun pollRedEnvelopePost(
        activeConfig: SiteAutoBrowseConfig,
        topicId: String,
        topicUrl: String,
        generation: Long,
        requestToken: String,
        deadlineElapsedMs: Long,
        continuation: () -> Unit,
    ) {
        if (!canContinueRedEnvelopeReply(topicId, generation) ||
            activeRedEnvelopePostToken != requestToken
        ) {
            cancelActiveRedEnvelopePost(requestToken)
            return continuation()
        }
        if (SystemClock.elapsedRealtime() > deadlineElapsedMs) {
            // 页面 Promise 未按时发布时主动 Abort，不能把未知状态计为成功。
            cancelActiveRedEnvelopePost(requestToken)
            AppLogger.info("Red Envelope POST result timed out")
            return continuation()
        }
        val view = activeRedEnvelopePostView
        if (view == null) {
            // WebView 引用已清理时同步释放 token，避免遗留不可再轮询的活动请求。
            cancelActiveRedEnvelopePost(requestToken)
            return continuation()
        }
        // 轮询脚本只读取自己的邮箱键，不扫描 DOM 或站点全局状态。
        view.evaluateJavascript(RedEnvelopePostScriptFactory.poll(requestToken)) { raw ->
            if (!canContinueRedEnvelopeReply(topicId, generation)) {
                cancelActiveRedEnvelopePost(requestToken)
                return@evaluateJavascript continuation()
            }
            when (val result = RedEnvelopePostScriptFactory.decode(raw)) {
                RedEnvelopePostPollResult.Pending -> handler.postDelayed(
                    {
                        pollRedEnvelopePost(
                            activeConfig,
                            topicId,
                            topicUrl,
                            generation,
                            requestToken,
                            deadlineElapsedMs,
                            continuation,
                        )
                    },
                    RED_ENVELOPE_POST_POLL_MS,
                )
                is RedEnvelopePostPollResult.Completed -> {
                    // 先清除本地所有权，避免 continuation 重入时误取消已经完成的请求。
                    clearActiveRedEnvelopePost(requestToken)
                    if (result.success) {
                        // 服务端返回有效帖子 ID 后才记录 URL 并更新计数。
                        topicReplyHistory.markReplied(topicUrl)
                        coordinator.update(
                            status = coordinator.currentState().status,
                            message = coordinator.currentState().message,
                            redEnvelopeReplyCount = coordinator.currentState().redEnvelopeReplyCount + 1,
                        )
                        AppLogger.info("Red Envelope POST /posts succeeded")
                        handler.postDelayed(continuation, activeConfig.redEnvelopeReply.submitSettleDelayMs)
                    } else {
                        topicReplyHistory.markFailed(topicUrl)
                        AppLogger.info(
                            "Red Envelope POST /posts failed: ${result.code}, status=${result.httpStatus}"
                        )
                        continuation()
                    }
                }
                null -> {
                    clearActiveRedEnvelopePost(requestToken)
                    AppLogger.info("Red Envelope POST result mailbox was unavailable")
                    continuation()
                }
            }
        }
    }

    private fun cancelActiveRedEnvelopePost(expectedToken: String? = activeRedEnvelopePostToken) {
        val token = activeRedEnvelopePostToken ?: return
        if (expectedToken != token) return
        // 取消脚本不等待返回；本地立即清除，使迟到轮询无法更新计数。
        activeRedEnvelopePostView?.evaluateJavascript(RedEnvelopePostScriptFactory.cancel(token), null)
        clearActiveRedEnvelopePost(token)
    }

    private fun clearActiveRedEnvelopePost(expectedToken: String) {
        // 旧回调只能清理自己创建的 token，不能覆盖后续主题的新请求。
        if (activeRedEnvelopePostToken != expectedToken) return
        activeRedEnvelopePostToken = null
        activeRedEnvelopePostView = null
    }

    /** 只读取红包组件的耗尽标记和剩余数量，不扫描正文、提示文案或编辑器。 */
    private fun buildRedEnvelopeInspectionScript(config: SiteAutoBrowseConfig): String {
        val replyConfig = config.redEnvelopeReply
        val envelopeSelector = JSONObject.quote(replyConfig.envelopeSelector)
        val exhaustedClass = JSONObject.quote(replyConfig.exhaustedClass)
        val remainingSelector = JSONObject.quote(replyConfig.remainingValueSelector)
        return """
            (function() {
              const envelope = document.querySelector($envelopeSelector);
              if (!envelope) return JSON.stringify({ found: false });
              const remaining = envelope.querySelector($remainingSelector);
              return JSON.stringify({
                found: true,
                exhausted: envelope.classList.contains($exhaustedClass),
                remainingText: remaining ? (remaining.textContent || '').trim() : ''
              });
            })();
        """.trimIndent()
    }

    /** 无法解析的站点返回按“不处理”降级，不能以异常或缺字段为理由尝试回复。 */
    private fun parseRedEnvelopeSnapshot(raw: String?): RedEnvelopePageSnapshot? = runCatching {
        val result = JSONObject(decodeJavascriptString(raw))
        RedEnvelopePageSnapshot(
            found = result.optBoolean("found", false),
            exhausted = result.optBoolean("exhausted", false),
            remainingText = result.optString("remainingText"),
        )
    }.getOrNull()

    private fun canContinueTopicAction(topicId: String, generation: Long): Boolean {
        if (!isCurrentTopicGeneration(generation) || currentTopic?.id != topicId) return false
        val activeConfig = config ?: return false
        val uri = runCatching { URI(taskTabWebView()?.url.orEmpty()) }.getOrNull() ?: return false
        if (uri.host?.lowercase() !in activeConfig.constraints.allowedHosts) return false
        return Regex("^/t/(?:topic/)?${Regex.escape(topicId)}(?:/[0-9]+)?/?$").matches(uri.path.orEmpty())
    }

    /**
     * 红包回复比普通阅读多一层用户授权；每个异步 DOM 或 fetch 回调重新检查，确保关闭
     * 开关后已排队的请求会被 AbortController 中止，不再继续轮询或更新成功计数。
     */
    private fun canContinueRedEnvelopeReply(topicId: String, generation: Long): Boolean =
        redEnvelopeReplyEnabled && canContinueTopicAction(topicId, generation)

    private fun visitNextTopic() {
        val view = taskTabWebView() ?: return
        val activeConfig = config ?: return
        if (!running) return
        cancelActiveRedEnvelopePost()
        handler.removeCallbacksAndMessages(null)
        val listAge = SystemClock.elapsedRealtime() - lastListLoadedElapsedMs
        if (queue.isEmpty() || listAge >= activeConfig.timing.listReloadIntervalMs) {
            scheduleListReload(
                if (queue.isEmpty()) ReloadReason.CANDIDATE_LIST_EXHAUSTED else ReloadReason.LIST_RELOAD_DUE
            )
            return
        }
        currentTopic = queue.removeFirst()
        currentTopicUserSelected = false
        currentTopicGeneration += 1
        publishQueueSnapshot()
        val activeGroupId = groupId ?: return
        val activeBoundaryGroupId = boundaryGroupId ?: return
        val activeTabId = tabId ?: return
        // 先固定候选快照，等待同组 action 时不再从可变队列重新选择帖子。
        val topic = requireNotNull(currentTopic)
        // 从打开主题到访问检查、停留、页尾提取和可选回复均不可被外部动作中断。
        // 返回值只表示是否同步进入；所有导航副作用统一放在授权回调中。
        groupAutomationBoundary.enterExclusiveSection(activeBoundaryGroupId, activeTabId) {
            // action-first 等待期间可能停止或替换会话，旧入口不得导航新 WebView。
            if (!running || groupId != activeGroupId || tabId != activeTabId || taskTabWebView() !== view) {
                groupAutomationBoundary.abandonExclusiveSection(activeBoundaryGroupId, activeTabId)
                return@enterExclusiveSection
            }
            coordinator.update(
                AutoBrowseStatus.LOADING_TOPIC,
                AutoBrowseMessage.OpeningTopic(topic.title),
                currentTopicId = topic.id,
                currentTopicTitle = topic.title,
            )
            view.loadUrl(topic.url)
        }
    }

    /** 安全边界先执行同 group 的排队动作，完成后再且仅再继续一次自动浏览。 */
    private fun leaveTopicAtSafeBoundary(continuation: () -> Unit) {
        val activeBoundaryGroupId = boundaryGroupId ?: return continuation()
        val activeTabId = tabId ?: return continuation()
        groupAutomationBoundary.leaveAtSafeBoundary(activeBoundaryGroupId, activeTabId) {
            if (running) continuation()
        }
    }

    private fun scheduleListReload(reason: ReloadReason) {
        val activeConfig = config ?: return
        val elapsed = SystemClock.elapsedRealtime() - lastListLoadedElapsedMs
        val delay = (activeConfig.timing.listReloadIntervalMs - elapsed).coerceAtLeast(1_000L)
        coordinator.update(
            AutoBrowseStatus.WAITING_FOR_LIST_RELOAD,
            AutoBrowseMessage.WaitingToReload(reason, delay / 1000),
        )
        cancelActiveRedEnvelopePost()
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ navigateToList(0) }, delay)
    }

    private fun navigateToList(delayMs: Long) {
        val view = taskTabWebView() ?: return
        val activeConfig = config ?: return
        if (!running) return
        cancelActiveRedEnvelopePost()
        handler.removeCallbacksAndMessages(null)
        val navigate = {
            if (running) {
                coordinator.update(AutoBrowseStatus.LOADING_LIST, AutoBrowseMessage.ReloadingList)
                view.loadUrl(activeConfig.listUrl)
            }
        }
        if (delayMs == 0L) navigate() else handler.postDelayed(navigate, delayMs)
    }

    private fun buildExtractionScript(config: SiteAutoBrowseConfig): String = buildCandidateExtractionScript(
        config = config,
        rowPreparation = """
            const rows = Array.from(document.querySelectorAll(${JSONObject.quote(config.selectors.row)}))
              .slice(0, ${config.timing.maxCandidates});
        """.trimIndent(),
    )

    private fun buildRelatedTopicExtractionScript(config: SiteAutoBrowseConfig): String {
        val related = config.relatedTopics
        val headingPatterns = JSONArray(related.headingTextRegexes).toString()
        return buildCandidateExtractionScript(
            config = config,
            rowPreparation = """
                const container = document.querySelector(${JSONObject.quote(related.containerSelector)});
                if (!container) return JSON.stringify([]);
                const headingPatterns = $headingPatterns.map(pattern => new RegExp(pattern, 'i'));
                const lists = Array.from(container.querySelectorAll(${JSONObject.quote(related.listSelector)}));
                const targetList = lists.find(list => {
                  const heading = Array.from(list.querySelectorAll(${JSONObject.quote(related.headingSelector)}))
                    .map(node => node.textContent || '').join(' ').trim();
                  return headingPatterns.some(pattern => pattern.test(heading));
                });
                if (!targetList) return JSON.stringify([]);
                const rows = Array.from(targetList.querySelectorAll(${JSONObject.quote(related.rowSelector)}))
                  .slice(0, ${related.maxCandidates});
            """.trimIndent(),
        )
    }

    private fun buildCandidateExtractionScript(
        config: SiteAutoBrowseConfig,
        rowPreparation: String,
    ): String {
        val selectors = config.selectors
        val restrictedSelectors = JSONArray(selectors.restrictedRowSelectors).toString()
        return """
            (function() {
              const restrictedSelectors = $restrictedSelectors;
              const isAccessRestricted = row => restrictedSelectors.some(selector =>
                row.matches(selector) || row.querySelector(selector) !== null
              );
              $rowPreparation
              const topics = rows.map((row, index) => {
                const link = row.querySelector(${JSONObject.quote(selectors.link)});
                if (!link) return null;
                const titleNode = row.querySelector(${JSONObject.quote(selectors.title)}) || link;
                const excerptNode = row.querySelector(${JSONObject.quote(selectors.excerpt)});
                const categoryNode = row.querySelector(${JSONObject.quote(selectors.category)});
                const repliesNode = row.querySelector(${JSONObject.quote(selectors.replies)});
                const categoryRaw = categoryNode ? (categoryNode.getAttribute('href') || categoryNode.innerText || '') : '';
                const categoryParts = categoryRaw.split('/').filter(Boolean);
                return {
                  id: row.getAttribute(${JSONObject.quote(selectors.topicIdAttribute)}) ||
                    link.getAttribute(${JSONObject.quote(selectors.topicIdAttribute)}) || '',
                  title: (titleNode.innerText || '').trim(),
                  url: new URL(link.getAttribute('href'), location.href).href,
                  excerpt: excerptNode ? (excerptNode.innerText || '').trim() : '',
                  categorySlug: (categoryParts[categoryParts.length - 1] || categoryRaw).trim().toLowerCase(),
                  replyCount: parseInt(repliesNode ? repliesNode.innerText : '0', 10) || 0,
                  unseen: row.classList.contains(${JSONObject.quote(selectors.unseenClass)}),
                  sourceIndex: index,
                  accessRestricted: isAccessRestricted(row)
                };
              }).filter(Boolean);
              return JSON.stringify(topics);
            })();
        """.trimIndent()
    }

    private fun parseCandidates(raw: String?): List<TopicCandidate> {
        val decoded = decodeJavascriptString(raw)
        val array = JSONArray(decoded)
        return List(array.length()) { index ->
            val item = array.getJSONObject(index)
            TopicCandidate(
                id = item.optString("id"),
                title = item.optString("title"),
                url = item.optString("url"),
                excerpt = item.optString("excerpt"),
                categorySlug = item.optString("categorySlug"),
                replyCount = item.optInt("replyCount"),
                unseen = item.optBoolean("unseen"),
                sourceIndex = item.optInt("sourceIndex", index),
                accessRestricted = item.optBoolean("accessRestricted", false),
            )
        }
    }

    private fun decodeJavascriptString(raw: String?): String = try {
        if (raw == null || raw == "null") "" else JSONArray("[$raw]").getString(0)
    } catch (error: Exception) {
        AppLogger.error("Unable to decode auto browse result", error)
        ""
    }

    private fun isListUrl(url: String, config: SiteAutoBrowseConfig): Boolean =
        runCatching { URI(url).path.trimEnd('/') == URI(config.listUrl).path.trimEnd('/') }.getOrDefault(false)

    private fun isTopicUrl(path: String, config: SiteAutoBrowseConfig): Boolean =
        Regex(config.constraints.topicUrlRegex).matches(path)

    private fun fail(message: AutoBrowseMessage) {
        stopInternal()
        coordinator.stop(message, failed = true)
    }

    private fun stopInternal() {
        val releasedBoundaryGroupId = boundaryGroupId
        val releasedTabId = tabId
        cancelActiveRedEnvelopePost()
        running = false
        handler.removeCallbacksAndMessages(null)
        if (releasedBoundaryGroupId != null && releasedTabId != null) {
            // 停止不应连带取消独立任务；abandon 会放弃续作并让已排队动作执行。
            // 同一调用同时覆盖已进入和 action-first 等待两种所有权状态。
            groupAutomationBoundary.abandonExclusiveSection(releasedBoundaryGroupId, releasedTabId)
        }
        queue.clear()
        currentTopic = null
        currentTopicUserSelected = false
        currentTopicGeneration += 1
        tabId = null
        groupId = null
        boundaryGroupId = null
        boundWebView = null
        config = null
        redEnvelopeReplyEnabled = false
    }

    private fun publishQueueSnapshot() {
        coordinator.replaceUpcomingTopics(
            queue.map { topic -> AutoBrowseQueueItem(topicId = topic.id, title = topic.title) }
        )
    }

    companion object {
        const val SITE_NODELOC = "nodeloc"
        private const val RED_ENVELOPE_POST_POLL_MS = 250L
        private const val RED_ENVELOPE_POST_RESULT_GRACE_MS = 2_000L
    }
}
