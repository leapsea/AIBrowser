package com.leapsea.aibrowser.ui.settings

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Switch
import android.widget.TextView
import com.leapsea.aibrowser.AppGraph
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.domain.translation.PageLanguageResolutionPolicy
import com.leapsea.aibrowser.domain.translation.TranslationModelManagementCoordinator
import com.leapsea.aibrowser.domain.translation.TranslationModelManagementError
import com.leapsea.aibrowser.domain.translation.TranslationModelManagementState
import com.leapsea.aibrowser.domain.translation.TranslationModelStorageSizes
import com.leapsea.aibrowser.domain.translation.TranslationModelDownloadPhase
import com.leapsea.aibrowser.domain.translation.TranslationModelDownloadPolicy
import com.leapsea.aibrowser.domain.translation.TranslationModelOperation
import com.leapsea.aibrowser.domain.translation.TranslationModelRequirementPolicy
import com.leapsea.aibrowser.domain.translation.TranslationSettings
import java.util.Locale

/**
 * 设置页“网页翻译”分区的绑定器：目标语种、模型下载网络条件与模型清单。
 *
 * 从 SettingsActivity 拆出，只持有本分区的 View 与回调；Activity 负责在 onCreate 调用 [bind]、
 * onResume/onNewIntent 调用 [render]、onDestroy 调用 [unbind]。
 * 模型状态来自进程级 TranslationModelManagementCoordinator，监听器只在绑定期间投影，
 * 回调可能晚于销毁，所有视图写入都经过 [uiAlive] 门。
 */
internal class TranslationSettingsSection(
    private val activity: Activity,
    private val graph: AppGraph,
    private val dp: (Int) -> Int,
) {
    // 翻译设置是应用级偏好，不承载任何单 Tab 运行开关。
    private lateinit var translationSourceLanguageValue: TextView
    private lateinit var translationTargetLanguageValue: TextView
    private lateinit var translationModelWifiOnlySwitch: Switch
    private lateinit var translationModelStatus: TextView
    private lateinit var translationRequiredModelsGroup: LinearLayout
    private lateinit var translationRequiredModelsContainer: LinearLayout
    private lateinit var translationModelDownloadedContainer: LinearLayout
    private lateinit var translationModelDownloadingContainer: LinearLayout
    private lateinit var translationModelWaitingContainer: LinearLayout
    private var bindingTranslationModelWifiOnlySwitch = false
    // Task 可以晚于 Activity 销毁回调，所有视图投影必须经过该门。
    private var uiAlive = false
    // 计时器在主线程触发，与视图投影处于同一线程。
    private val translationModelTimeoutHandler = Handler(Looper.getMainLooper())
    private val translationModelTimeouts = mutableMapOf<String, Runnable>()
    // 已下载模型的磁盘占用，后台统计后回填；[sizedLanguageTags] 记录本次统计对应的已下载集合。
    private var modelSizes = TranslationModelStorageSizes()
    private var sizedLanguageTags: Set<String>? = null
    // 仅由浏览页缺少模型时传入；普通设置入口显示“开始翻译时自动识别”。
    private var currentPageSourceLanguageTag: String? = null
    // Coordinator 不持有 Activity；监听器只在当前实例存活期间把进程级状态投影到列表。
    private val translationModelStateListener = TranslationModelManagementCoordinator.Listener { state ->
        activity.runOnUiThread {
            translationModelTimeouts.keys
                .filter { it !in state.downloadingLanguageTags }
                .forEach(::cancelTranslationModelTimeout)
            if (uiAlive) renderTranslationModelState(state)
        }
    }

    /** 查找本分区 View、注册交互与模型状态监听；[intent] 可携带当前网页源语种。 */
    // View 查找集中在此处，分区布局缺失时会在打开设置页时立即暴露。
    fun bind(intent: Intent) {
        translationSourceLanguageValue = activity.findViewById(R.id.translation_source_language_value)
        translationTargetLanguageValue = activity.findViewById(R.id.translation_target_language_value)
        translationModelWifiOnlySwitch = activity.findViewById(R.id.translation_model_wifi_only_switch)
        translationModelStatus = activity.findViewById(R.id.translation_model_status)
        translationRequiredModelsGroup = activity.findViewById(R.id.translation_required_models_group)
        translationRequiredModelsContainer = activity.findViewById(R.id.translation_required_models_container)
        translationModelDownloadedContainer = activity.findViewById(R.id.translation_model_downloaded_container)
        translationModelDownloadingContainer = activity.findViewById(R.id.translation_model_downloading_container)
        translationModelWaitingContainer = activity.findViewById(R.id.translation_model_waiting_container)
        currentPageSourceLanguageTag = sourceLanguageFrom(intent)
        activity.findViewById<View>(R.id.translation_target_language_row).setOnClickListener { showTargetLanguagePicker() }
        // Switch 的程序化回显不得触发二次保存。
        translationModelWifiOnlySwitch.setOnCheckedChangeListener { _, enabled ->
            if (!bindingTranslationModelWifiOnlySwitch) saveTranslationWifiOnly(enabled)
        }
        // 注册后协调器会立即回调当前状态。
        uiAlive = true
        graph.translationModelManagementCoordinator.addListener(translationModelStateListener)
    }

    /** 通知或浏览页再次打开翻译分区时更新源语种；未携带时保留原值。 */
    // 在 onNewIntent 中调用，随后由 Activity 触发 render。
    fun updateSourceLanguage(intent: Intent) {
        sourceLanguageFrom(intent)?.let { currentPageSourceLanguageTag = it }
    }

    /** 先关闭 UI 门并退订进程级状态，再交给 Activity 继续销毁。 */
    fun unbind() {
        uiAlive = false
        translationModelTimeouts.keys.toList().forEach(::cancelTranslationModelTimeout)
        graph.translationModelManagementCoordinator.removeListener(translationModelStateListener)
    }

    // 只接受目录内支持的语言标签，外部 Intent 无法注入任意文本。
    private fun sourceLanguageFrom(intent: Intent): String? =
        PageLanguageResolutionPolicy.normalizeSupportedTag(
            intent.getStringExtra(SettingsActivity.EXTRA_PAGE_SOURCE_LANGUAGE_TAG),
            graph.translationLanguageCatalog.supportedLanguageTags().toSet(),
        )

    /** 目标语种来自当前 ML Kit 版本，并按当前应用语言显示和排序。 */
    fun showTargetLanguagePicker() {
        // 每次打开都重新读取偏好，避免使用分区绑定时的旧快照。
        val current = graph.translationSettingsRepository.load()
        // 目标列表排除固定源语言 English，并按本地化名称排序。
        val languageTags = graph.translationLanguageCatalog.supportedLanguageTags()
            .sortedBy(::translationLanguageLabel)
        // 当前目标不在支持列表中（例如 SDK 升级后移除）时默认选中第一项。
        val selectedIndex = languageTags.indexOf(current.targetLanguageTag).coerceAtLeast(0)
        AlertDialog.Builder(activity)
            .setTitle(R.string.translation_settings_choose_target)
            .setSingleChoiceItems(
                languageTags.map(::translationLanguageLabel).toTypedArray(),
                selectedIndex,
            ) { dialog, index ->
                // 对话框索引与排序后的标签列表一一对应。
                val selected = languageTags[index]
                // 选中现值只关闭对话，不引发模型查询和偏好写入。
                if (selected == current.targetLanguageTag) {
                    dialog.dismiss()
                    return@setSingleChoiceItems
                }
                runCatching {
                    graph.translationSettingsRepository.save(current.copy(targetLanguageTag = selected))
                }.onSuccess {
                    // 保存成功后立即切换到新语种的模型状态。
                    dialog.dismiss()
                    render()
                }.onFailure {
                    translationModelStatus.setText(R.string.translation_settings_save_failed)
                }
            }
            // 取消不写入任何偏好。
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
    }

    private fun translationLanguageLabel(languageTag: String): String {
        // 显示名只用于 UI，Repository 和 ML Kit 始终交换标准语言标签。
        val displayLocale = activity.resources.configuration.locales[0]
        // 系统不认识的标签退回大写代码，至少保证列表可辨认。
        val label = Locale.forLanguageTag(languageTag).getDisplayName(displayLocale).ifBlank {
            languageTag.uppercase(Locale.ROOT)
        }
        // 部分语言的显示名首字母为小写，统一按当前语言规则首字母大写。
        return label.replaceFirstChar { character ->
            if (character.isLowerCase()) character.titlecase(displayLocale) else character.toString()
        }
    }

    /** 本方法只投影本地偏好和协调器快照，不直接创建 ML Kit Task。 */
    fun render() {
        // 源语种只在从浏览页带入时显示具体语言，否则提示“开始翻译时自动识别”。
        val settings = graph.translationSettingsRepository.load()
        translationSourceLanguageValue.text = currentPageSourceLanguageTag
            ?.let(::translationLanguageLabel)
            ?: activity.getString(R.string.translation_settings_source_pending)
        // 目标语种同时写入朗读文本，读屏用户能听到当前选择。
        val label = translationLanguageLabel(settings.targetLanguageTag)
        translationTargetLanguageValue.text = label
        activity.findViewById<View>(R.id.translation_target_language_row).contentDescription = activity.getString(
            R.string.translation_settings_target_description,
            label,
        )
        // 程序化回显期间置位门标志，监听器据此跳过保存。
        bindingTranslationModelWifiOnlySwitch = true
        translationModelWifiOnlySwitch.isChecked = settings.wifiOnlyModelDownload
        bindingTranslationModelWifiOnlySwitch = false
        renderTranslationModelState(graph.translationModelManagementCoordinator.currentState())
    }

    private fun saveTranslationWifiOnly(enabled: Boolean) {
        // 以写入前的值作为失败回滚目标。
        val previous = graph.translationSettingsRepository.load()
        // 写入失败必须回滚 Switch，不让 UI 显示未落盘的网络策略。
        runCatching {
            graph.translationSettingsRepository.save(previous.copy(wifiOnlyModelDownload = enabled))
        }.onSuccess {
            // 策略变更后重新渲染列表，使各行按钮捕获最新的网络约束。
            renderTranslationModelState(graph.translationModelManagementCoordinator.currentState())
        }.onFailure {
            bindingTranslationModelWifiOnlySwitch = true
            translationModelWifiOnlySwitch.isChecked = previous.wifiOnlyModelDownload
            bindingTranslationModelWifiOnlySwitch = false
            translationModelStatus.setText(R.string.translation_settings_save_failed)
        }
    }

    // 当前网页所需模型与完整模型清单分两块展示，两者共用同一份状态快照。
    private fun renderTranslationModelState(state: TranslationModelManagementState) {
        renderTranslationRequiredModels(state)
        renderTranslationModelGroups(state)
    }

    /** 翻译深链只突出当前源语种和目标语种，让用户不用在完整清单中定位。 */
    private fun renderTranslationRequiredModels(state: TranslationModelManagementState) {
        // 普通设置入口没有源语种，不显示“当前网页所需”分组。
        val sourceLanguageTag = currentPageSourceLanguageTag
        if (sourceLanguageTag == null) {
            translationRequiredModelsGroup.visibility = View.GONE
            translationRequiredModelsContainer.removeAllViews()
            return
        }
        val settings = graph.translationSettingsRepository.load()
        // 缺失模型由领域策略计算，界面不重复实现“源/目标是否已下载”的判断。
        val requiredTags = TranslationModelRequirementPolicy.missingLanguageTags(
            sourceLanguageTag,
            settings.targetLanguageTag,
            state.downloadedLanguageTags,
        )
        // 源与目标相同时只显示一行；已就绪且不在操作中的模型不再突出显示。
        val activeTags = listOf(sourceLanguageTag, settings.targetLanguageTag).distinct().filter { languageTag ->
            languageTag in requiredTags ||
                languageTag in state.downloadingLanguageTags ||
                languageTag in state.deletingLanguageTags
        }
        translationRequiredModelsGroup.visibility = if (activeTags.isEmpty()) View.GONE else View.VISIBLE
        // 列表整体重建：模型数量很少，增量更新带来的复杂度不值得。
        translationRequiredModelsContainer.removeAllViews()
        activeTags.forEachIndexed { index, languageTag ->
            if (index > 0) translationRequiredModelsContainer.addView(cardDivider())
            translationRequiredModelsContainer.addView(
                createTranslationModelRow(
                    translationRequiredModelsContainer,
                    languageTag,
                    translationModelRowState(languageTag, state),
                    settings,
                    state,
                    // 本卡片混合下载中、等待下载等状态，行内需保留状态文案。
                    underStateHeader = false,
                ),
            )
        }
    }

    /** 按已下载、下载中、等待下载三个互斥集合重建列表，状态不会依赖行位置。 */
    private fun renderTranslationModelGroups(state: TranslationModelManagementState) {
        val settings = graph.translationSettingsRepository.load()
        // 已下载但不再受支持的旧模型也要显示，便于用户删除。
        val supported = graph.translationLanguageCatalog.supportedLanguageTags().toSet()
        val visibleTags = (supported + state.downloadedLanguageTags + listOfNotNull(currentPageSourceLanguageTag))
            .sortedBy(::translationLanguageLabel)
        // 三组互斥：下载中优先于已下载，避免重复下载时同一语言出现两次。
        val downloading = visibleTags.filter { it in state.downloadingLanguageTags }
        val downloaded = visibleTags.filter {
            it in state.downloadedLanguageTags && it !in state.downloadingLanguageTags
        }
        // 其余支持但未下载的语言归入等待下载。
        val waiting = visibleTags.filter {
            it !in state.downloadedLanguageTags && it !in state.downloadingLanguageTags
        }

        renderTranslationModelGroup(
            translationModelDownloadedContainer,
            downloaded,
            TranslationModelRowState.DOWNLOADED,
            settings,
            state,
        )
        renderTranslationModelGroup(
            translationModelDownloadingContainer,
            downloading,
            TranslationModelRowState.DOWNLOADING,
            settings,
            state,
        )
        renderTranslationModelGroup(
            translationModelWaitingContainer,
            waiting,
            TranslationModelRowState.WAITING,
            settings,
            state,
        )
        // 汇总状态显示在分组之上，失败原因优先于计数。
        translationModelStatus.text = translationModelStatusText(
            state,
            downloadedCount = downloaded.size,
            downloadingCount = downloading.size,
        )
        refreshModelSizesIfNeeded(state)
    }

    /**
     * 已下载集合变化后在后台重新统计模型占用，完成后重新投影；集合未变时不重复读盘。
     * 统计结果只用于展示，读取失败时不显示大小。
     */
    private fun refreshModelSizesIfNeeded(state: TranslationModelManagementState) {
        if (!state.initialized) return
        val tags = state.downloadedLanguageTags
        if (tags == sizedLanguageTags) return
        sizedLanguageTags = tags
        graph.ioExecutor.execute {
            val sizes = runCatching { graph.translationModelStorageInspector.sizes(tags) }
                .getOrDefault(TranslationModelStorageSizes())
            activity.runOnUiThread {
                // 页面已关闭或期间又有新的下载/删除，丢弃这次过期结果。
                if (!uiAlive || sizedLanguageTags != tags) return@runOnUiThread
                modelSizes = sizes
                renderTranslationModelState(graph.translationModelManagementCoordinator.currentState())
            }
        }
    }

    private fun renderTranslationModelGroup(
        container: LinearLayout,
        languageTags: List<String>,
        rowState: TranslationModelRowState,
        settings: TranslationSettings,
        state: TranslationModelManagementState,
    ) {
        // 空分组在卡片内显示占位文字，保持三个分组的视觉结构稳定。
        container.removeAllViews()
        if (languageTags.isEmpty()) {
            container.addView(TextView(activity).apply {
                setText(R.string.translation_model_group_empty)
                setTextColor(activity.getColor(R.color.text_secondary))
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(56)
                setPadding(dp(16), dp(8), dp(16), dp(8))
            })
            return
        }
        // 同组模型合并在一张卡片内，行之间插入与卡片条目一致的缩进分割线。
        languageTags.forEachIndexed { index, languageTag ->
            if (index > 0) container.addView(cardDivider())
            container.addView(
                createTranslationModelRow(container, languageTag, rowState, settings, state, underStateHeader = true),
            )
        }
    }

    /** 与布局中 SettingsCardDivider 样式一致：1dp 高、两侧缩进 16dp。 */
    private fun cardDivider(): View = View(activity).apply {
        setBackgroundColor(activity.getColor(R.color.divider))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
            marginStart = dp(16)
            marginEnd = dp(16)
        }
    }

    /**
     * @param underStateHeader 行位于“已下载 / 下载中 / 等待下载”分组内时为 true：分组标题已说明状态，
     * 行内不再重复“尚未下载”“可离线使用”等文案；“当前网页所需”卡片混合多种状态，需保留状态文案。
     */
    private fun createTranslationModelRow(
        parent: LinearLayout,
        languageTag: String,
        rowState: TranslationModelRowState,
        settings: TranslationSettings,
        state: TranslationModelManagementState,
        underStateHeader: Boolean,
    ): View {
        // 每行由布局资源生成，内容全部在此绑定，不复用旧行。
        val row = activity.layoutInflater.inflate(R.layout.item_translation_model, parent, false)
        // 删除中的模型与下载中一样显示进度、隐藏操作按钮。
        val deleting = languageTag in state.deletingLanguageTags
        row.findViewById<TextView>(R.id.translation_model_language).text =
            translationLanguageLabel(languageTag)
        // 只有源语言或目标语言模型显示角色标签；“其他模型”不提供信息，不显示。
        row.findViewById<TextView>(R.id.translation_model_role).apply {
            val role = translationModelRoleText(languageTag, settings)
            visibility = if (role == null) View.GONE else View.VISIBLE
            role?.let(::setText)
        }
        val detail = translationModelDetail(languageTag, rowState, settings, deleting, underStateHeader)
        row.findViewById<TextView>(R.id.translation_model_detail).apply {
            visibility = if (detail == null) View.GONE else View.VISIBLE
            text = detail
        }
        // 忙碌态只显示进度条，防止重复提交下载或删除。
        val progress = row.findViewById<ProgressBar>(R.id.translation_model_progress)
        val action = row.findViewById<Button>(R.id.translation_model_action)
        val busy = deleting || rowState == TranslationModelRowState.DOWNLOADING
        progress.visibility = if (busy) View.VISIBLE else View.GONE
        action.visibility = if (busy) View.GONE else View.VISIBLE
        if (!busy) configureTranslationModelAction(action, languageTag, rowState, settings)
        return row
    }

    /**
     * 行内说明只保留分组标题无法表达的信息：删除中、等待 Wi-Fi、模型占用大小。
     * 不在状态分组内时（当前网页所需卡片）完整显示状态。返回 null 表示不显示说明行。
     */
    private fun translationModelDetail(
        languageTag: String,
        rowState: TranslationModelRowState,
        settings: TranslationSettings,
        deleting: Boolean,
        underStateHeader: Boolean,
    ): String? {
        val sizeBytes = modelSizes.perLanguageBytes[languageTag]?.takeIf { it > 0L }
        return when {
            deleting -> activity.getString(R.string.translation_model_deleting_detail)
            rowState == TranslationModelRowState.DOWNLOADING -> when (
                TranslationModelDownloadPolicy.phase(settings.wifiOnlyModelDownload, isOnUnmeteredNetwork())
            ) {
                // 等待 Wi-Fi 时说明原因，避免看起来像卡住；正常下载由分组标题与进度圈表达。
                TranslationModelDownloadPhase.WAITING_FOR_WIFI -> activity.getString(R.string.translation_model_waiting_wifi_detail)
                TranslationModelDownloadPhase.DOWNLOADING ->
                    if (underStateHeader) null else activity.getString(R.string.translation_model_downloading_detail)
            }
            rowState == TranslationModelRowState.DOWNLOADED -> when {
                underStateHeader -> sizeBytes?.let(::formatBytes)
                sizeBytes != null -> activity.getString(R.string.translation_model_available_offline_size, formatBytes(sizeBytes))
                else -> activity.getString(R.string.translation_model_available_offline)
            }
            else -> if (underStateHeader) null else activity.getString(R.string.translation_model_waiting_detail)
        }
    }

    private fun translationModelRowState(
        languageTag: String,
        state: TranslationModelManagementState,
    // 行状态由集合成员关系推导，与所在分组无关。
    ): TranslationModelRowState = when {
        languageTag in state.downloadingLanguageTags -> TranslationModelRowState.DOWNLOADING
        languageTag in state.downloadedLanguageTags -> TranslationModelRowState.DOWNLOADED
        else -> TranslationModelRowState.WAITING
    }

    private fun translationModelRoleText(languageTag: String, settings: TranslationSettings): Int? {
        // 角色标签只用于标出当前网页源语种与目标语种；其他模型返回 null 不显示标签。
        val source = languageTag == currentPageSourceLanguageTag
        val target = languageTag == settings.targetLanguageTag
        return when {
            source && target -> R.string.translation_model_role_source_and_target
            source -> R.string.translation_model_role_source
            target -> R.string.translation_model_role_target
            else -> null
        }
    }

    private fun configureTranslationModelAction(
        action: Button,
        languageTag: String,
        rowState: TranslationModelRowState,
        settings: TranslationSettings,
    ) {
        // 英语是 ML Kit 的枢轴语言，删除后会影响所有翻译方向。
        if (languageTag == "en") {
            // 英语模型通常内置，不提供删除或重复下载入口。
            action.visibility = View.GONE
            return
        }
        // 已下载显示删除，其余显示下载；操作都交给进程级协调器执行。
        if (rowState == TranslationModelRowState.DOWNLOADED) {
            action.setText(R.string.translation_model_delete)
            action.setOnClickListener {
                graph.translationModelManagementCoordinator.delete(languageTag)
            }
        } else {
            action.setText(R.string.translation_model_download)
            action.setOnClickListener {
                // Wi-Fi 策略在提交时快照，之后的 Switch 变化只��影响新任务。
                graph.translationModelManagementCoordinator.download(
                    languageTag,
                    settings.wifiOnlyModelDownload,
                )
                scheduleTranslationModelTimeout(languageTag)
            }
        }
    }

    private fun scheduleTranslationModelTimeout(languageTag: String) {
        // 同一语言重复点击只保留最新的超时计时器。
        cancelTranslationModelTimeout(languageTag)
        val timeout = Runnable {
            translationModelTimeouts.remove(languageTag)
            graph.translationModelManagementCoordinator.expireDownload(languageTag)
        }
        translationModelTimeouts[languageTag] = timeout
        translationModelTimeoutHandler.postDelayed(timeout, TranslationModelDownloadPolicy.STALLED_DOWNLOAD_TIMEOUT_MS)
    }

    /** 当前默认网络是否不计流量（通常为 Wi-Fi），与 ML Kit 的 requireWifi 条件一致。 */
    private fun isOnUnmeteredNetwork(): Boolean {
        val connectivity = activity.getSystemService(ConnectivityManager::class.java) ?: return false
        val capabilities = connectivity.getNetworkCapabilities(connectivity.activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private fun cancelTranslationModelTimeout(languageTag: String) {
        // 下载完成或分区解绑时取消计时，避免误判失败。
        translationModelTimeouts.remove(languageTag)?.let(translationModelTimeoutHandler::removeCallbacks)
    }

    private fun translationModelStatusText(
        state: TranslationModelManagementState,
        downloadedCount: Int,
        downloadingCount: Int,
    // 刷新中、失败、未初始化、正常四种状态互斥，按此优先级选择文案。
    ): String = when {
        state.refreshing -> activity.getString(R.string.translation_model_status_checking)
        state.error != null -> translationModelErrorText(state.error)
        !state.initialized -> activity.getString(R.string.translation_model_status_on_demand)
        // 读到模型目录且有已下载模型时附上总占用。
        downloadedCount > 0 && (modelSizes.totalBytes ?: 0L) > 0L -> activity.getString(
            R.string.translation_model_status_summary_size,
            downloadedCount,
            downloadingCount,
            formatBytes(modelSizes.totalBytes ?: 0L),
        )
        else -> activity.getString(
            R.string.translation_model_status_summary,
            downloadedCount,
            downloadingCount,
        )
    }

    // 按系统区域格式化为 KB/MB，与系统存储设置的显示一致。
    private fun formatBytes(bytes: Long): String = Formatter.formatShortFileSize(activity, bytes)

    // 按失败的操作类型选择文案，不展示 SDK 的异常文本。
    private fun translationModelErrorText(error: TranslationModelManagementError): String = activity.getString(
        when (error.operation) {
            TranslationModelOperation.REFRESH -> R.string.translation_model_status_failed
            TranslationModelOperation.DOWNLOAD -> R.string.translation_model_download_failed
            TranslationModelOperation.DELETE -> R.string.translation_model_delete_failed
        },
    )

    // 行状态只在本分区内使用。
    private enum class TranslationModelRowState {
        DOWNLOADED,
        DOWNLOADING,
        WAITING,
    }
}
