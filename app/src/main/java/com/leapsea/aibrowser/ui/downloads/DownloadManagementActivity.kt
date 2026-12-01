package com.leapsea.aibrowser.ui.downloads

import android.Manifest
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
import android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
import android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.ImageButton
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.appGraph
import com.leapsea.aibrowser.core.AppLogger
import com.leapsea.aibrowser.domain.download.DownloadActiveSortOrder
import com.leapsea.aibrowser.domain.download.DownloadConcurrencyPolicy
import com.leapsea.aibrowser.domain.download.DownloadFileNamePolicy
import com.leapsea.aibrowser.domain.download.DownloadSettings
import com.leapsea.aibrowser.domain.download.DownloadThreadPolicy
import com.leapsea.aibrowser.domain.download.DownloadUrlPolicy
import com.leapsea.aibrowser.domain.download.DownloadUse
import com.leapsea.aibrowser.domain.download.tasks.CreateDownloadTaskRequest
import com.leapsea.aibrowser.domain.download.tasks.DownloadDestinationMode
import com.leapsea.aibrowser.domain.download.tasks.DownloadFailureCode
import com.leapsea.aibrowser.domain.download.tasks.DownloadTaskContract
import com.leapsea.aibrowser.ui.base.BaseChildActivity
import com.leapsea.aibrowser.ui.base.ScreenViewModelFactory
import com.leapsea.aibrowser.ui.moremenu.MoreMenuButton
import java.net.URLConnection
import kotlin.math.min

/**
 * 通用下载管理页，也是创建下载任务的唯一 UI 入口。
 *
 * URL、目录 URI、引擎参数与当前请求头经 Provider 创建独立任务；列表只接收摘要。
 */
class DownloadManagementActivity : BaseChildActivity() {
    private val viewModel: DownloadManagementViewModel by viewModels {
        ScreenViewModelFactory { DownloadManagementViewModel(appGraph.downloadSettingsRepository) }
    }
    private val authorizationViewModel: PendingDownloadAuthorizationViewModel by viewModels()
    // 保留原始返回 Intent，授权 flags 仍可参与 SAF 持久化权限校验。
    private val directoryLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        handleDirectoryResult(result.resultCode, result.data)
    }
    // 设置页只往返任务 ID，文件 URI 返回后从 Provider 重新解析。
    private val unknownSourcesLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        val taskId = pendingApkTaskId.also { pendingApkTaskId = null } ?: return@registerForActivityResult
        val displayName = pendingApkDisplayName.also { pendingApkDisplayName = null }.orEmpty()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            toast(R.string.download_apk_permission_denied)
            return@registerForActivityResult
        }
        openCompletedOutput(taskId, displayName)
    }
    // 通知权限只在首次成功创建任务后请求；拒绝不影响下载本身。
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }
    private lateinit var client: DownloadTaskClient
    private lateinit var empty: TextView
    private lateinit var emptyContainer: View
    private lateinit var emptyHint: TextView
    private lateinit var emptyIcon: ImageView
    private lateinit var emptyAction: Button
    private lateinit var summaryContainer: View
    private lateinit var summarySpeed: TextView
    private lateinit var snackbar: View
    private lateinit var snackbarMessage: TextView
    private lateinit var snackbarAction: Button
    private val hideSnackbar = Runnable { setSnackbarVisible(false) }
    // 列表在 XML 中的底部留白；提示条出现时临时加高，收起后恢复，避免常驻空白。
    private var listBasePaddingBottom = 0
    // 由浏览器交接进入时，创建成功的提示提供“返回网页”，避免用户在下载页迷失。
    private var launchedFromBrowser = false
    private lateinit var list: ListView
    private lateinit var summary: TextView
    private lateinit var newButton: MoreMenuButton
    private lateinit var activeButton: MoreMenuButton
    private lateinit var completedButton: MoreMenuButton
    private lateinit var failedButton: MoreMenuButton
    private lateinit var moreButton: MoreMenuButton
    private lateinit var taskAdapter: TaskAdapter

    private var latestState = DownloadManagementState()
    private var pendingCreate: PendingCreate? = null
    private var pendingDialogDraft: CreateDialogDraft? = null
    private var folderRequestPurpose = FolderRequestPurpose.SETTINGS
    private var incomingUrl: String = ""
    private var incomingDisplayName: String = ""
    private var createDialog: AlertDialog? = null
    private var createUrlInput: EditText? = null
    private var createNameInput: EditText? = null
    private var createDialogError: String? = null
    private var pendingApkTaskId: String? = null
    private var pendingApkDisplayName: String? = null
    // 已取得的目录授权在设置 IPC 完成前保留，重建后可以幂等继续保存。
    private var pendingDirectoryUri: String? = null
    private val resolvedOutputs = mutableMapOf<String, ResolvedDownloadOutput>()
    private val resolvingOutputIds = mutableSetOf<String>()
    private val unavailableOutputIds = mutableSetOf<String>()
    private val outputCallbacks = mutableMapOf<String, MutableList<(ResolvedDownloadOutput?) -> Unit>>()

    /**
     * 页面只组装下载 Provider 投影和用户动作，不直接持有 Worker 或数据库实例。
     * 外部 URL 通过一次性令牌消费，避免 Intent 重放重复创建任务。
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setChildContentView(R.layout.activity_download_management, R.string.download_management_title)
        setChildIconAction(R.drawable.ic_settings, R.string.download_settings_action_description, ::showSettingsDialog)

        client = DownloadTaskClient(this)
        empty = findViewById(R.id.download_empty)
        emptyContainer = findViewById(R.id.download_empty_container)
        emptyHint = findViewById(R.id.download_empty_hint)
        emptyIcon = findViewById(R.id.download_empty_icon)
        emptyAction = findViewById(R.id.download_empty_action)
        summaryContainer = findViewById(R.id.download_active_summary_container)
        summarySpeed = findViewById(R.id.download_active_speed)
        snackbar = findViewById(R.id.download_snackbar)
        snackbarMessage = findViewById(R.id.download_snackbar_message)
        snackbarAction = findViewById(R.id.download_snackbar_action)
        list = findViewById(R.id.download_task_list)
        listBasePaddingBottom = list.paddingBottom
        // 提示条高度随文案行数变化，布局完成后再按实际高度为列表预留底部空间。
        snackbar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateListBottomPadding() }
        summary = findViewById(R.id.download_active_summary)
        taskAdapter = TaskAdapter()
        list.adapter = taskAdapter
        newButton = findViewById(R.id.download_nav_new)
        activeButton = findViewById(R.id.download_nav_active)
        completedButton = findViewById(R.id.download_nav_completed)
        failedButton = findViewById(R.id.download_nav_failed)
        moreButton = findViewById(R.id.download_nav_more)

        val incomingDraft = if (savedInstanceState == null) {
            PendingDownloadUrlCoordinator.consume(intent.getStringExtra(EXTRA_PENDING_URL_TOKEN))
        } else {
            null
        }
        incomingDraft?.let { authorizationViewModel.set(it.url, it.requestHeaders) }
        launchedFromBrowser = savedInstanceState?.getBoolean(STATE_FROM_BROWSER) ?: (incomingDraft != null)
        incomingUrl = savedInstanceState?.getString(STATE_INCOMING_URL) ?: incomingDraft?.url.orEmpty()
        incomingDisplayName = savedInstanceState?.getString(STATE_INCOMING_NAME)
            ?: incomingDraft?.displayName.orEmpty()
        pendingCreate = savedInstanceState?.let(::restorePendingCreate)
        pendingDialogDraft = savedInstanceState?.let(::restoreDialogDraft)
        folderRequestPurpose = savedInstanceState?.getString(STATE_FOLDER_PURPOSE)
            ?.let { runCatching { FolderRequestPurpose.valueOf(it) }.getOrNull() }
            ?: FolderRequestPurpose.SETTINGS
        pendingApkTaskId = savedInstanceState?.getString(STATE_PENDING_APK_TASK_ID)
        pendingApkDisplayName = savedInstanceState?.getString(STATE_PENDING_APK_DISPLAY_NAME)
        // 只恢复用户已取得的目录授权，不推导或申请额外文件权限。
        pendingDirectoryUri = savedInstanceState?.getString(STATE_PENDING_DIRECTORY_URI)
        // 筛选是界面状态，重建后保持所在分类，不改变引擎任务状态。
        (savedInstanceState?.getString(STATE_FILTER) ?: intent.getStringExtra(EXTRA_INITIAL_FILTER))?.let { value ->
            runCatching { DownloadFilter.valueOf(value) }.getOrNull()?.let(viewModel::selectFilter)
        }
        createDialogError = savedInstanceState?.getString(STATE_CREATE_ERROR)
        newButton.setOnClickListener { showCreateDialog(consumeIncomingDraftForUserCreate()) }
        emptyAction.setOnClickListener { showCreateDialog(consumeIncomingDraftForUserCreate()) }
        activeButton.setOnClickListener { selectFilter(DownloadFilter.ACTIVE) }
        completedButton.setOnClickListener { selectFilter(DownloadFilter.COMPLETED) }
        failedButton.setOnClickListener { selectFilter(DownloadFilter.FAILED) }
        moreButton.setOnClickListener { showBatchActions() }
        list.setOnItemClickListener { _, _, position, _ ->
            latestState.visibleRows.getOrNull(position)?.let { row ->
                if (row.status == "COMPLETED") openCompletedOutput(row) else showTaskActions(row)
            }
        }
        // 长按任意行进入该任务的完整菜单；完成项菜单包含打开、分享、位置与删除。
        list.setOnItemLongClickListener { _, _, position, _ ->
            latestState.visibleRows.getOrNull(position)?.let { row ->
                if (row.status == "COMPLETED") showCompletedActions(row) else showTaskActions(row)
            } != null
        }

        viewModel.state.observe(this, ::render)
        viewModel.finished.observe(this) { event -> event.consume().lastOrNull()?.let(::announceFinished) }
        client.observe(::refresh)
        refresh()
        val restoredDialog = savedInstanceState?.getBoolean(STATE_CREATE_DIALOG_VISIBLE) == true
        lifecycleScope.launch {
            // 设置 IPC 完成后才允许创建任务，避免把占位默认值误当成用户配置。
            // 数据由默认进程确认后再恢复待创建草稿，避免套用占位并发数和目录。
            val loaded = viewModel.reloadSettings().await()
            if (loaded.isFailure) { toast(R.string.download_settings_unavailable); return@launch }
            val directory = pendingDirectoryUri
            // 未完成的目录保存优先继续，不能同时再弹一份创建对话框。
            if (directory != null) saveDirectorySelection(Uri.parse(directory))
            else if (restoredDialog) showCreateDialog(pendingDialogDraft ?: CreateDialogDraft())
            else if (incomingUrl.isNotBlank()) showCreateDialog(consumeIncomingDraft())
        }
    }

    /**
     * 系统文件选择器可能触发 Activity 重建，因此保存未提交草稿与授权用途。
     * URL 仍只进入实例状态或同步 Provider 调用，不会写进任务列表、日志或 Work Data。
     */
    override fun onSaveInstanceState(outState: Bundle) {
        val visibleDraft = currentCreateDialogDraft()
        outState.putString(STATE_INCOMING_URL, incomingUrl)
        outState.putString(STATE_INCOMING_NAME, incomingDisplayName)
        outState.putBoolean(STATE_CREATE_DIALOG_VISIBLE, createDialog?.isShowing == true)
        outState.putString(STATE_CREATE_URL, visibleDraft?.url ?: pendingDialogDraft?.url)
        outState.putString(STATE_CREATE_NAME, visibleDraft?.displayName ?: pendingDialogDraft?.displayName)
        outState.putString(STATE_CREATE_ERROR, createDialogError)
        outState.putString(STATE_PENDING_URL, pendingCreate?.url)
        outState.putString(STATE_PENDING_NAME, pendingCreate?.displayName)
        outState.putString(STATE_FOLDER_PURPOSE, folderRequestPurpose.name)
        outState.putString(STATE_PENDING_APK_TASK_ID, pendingApkTaskId)
        outState.putString(STATE_PENDING_APK_DISPLAY_NAME, pendingApkDisplayName)
        // 目录写入是可重复的设置操作，保存其进度只为恢复尚未完成的 UI 交接。
        outState.putString(STATE_PENDING_DIRECTORY_URI, pendingDirectoryUri)
        outState.putString(STATE_FILTER, latestState.filter.name)
        outState.putBoolean(STATE_FROM_BROWSER, launchedFromBrowser)
        super.onSaveInstanceState(outState)
    }

    /** 页面已在栈顶时点击下载通知，只切换到通知指定的分类，不重放创建草稿。 */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_INITIAL_FILTER)
            ?.let { value -> runCatching { DownloadFilter.valueOf(value) }.getOrNull() }
            ?.let(::selectFilter)
    }

    /** 页面销毁后关闭 ContentObserver，迟到的 Provider 回调不再刷新已释放的 View。 */
    override fun onDestroy() {
        snackbar.removeCallbacks(hideSnackbar)
        createDialog?.dismiss()
        createDialog = null
        createUrlInput = null
        createNameInput = null
        resolvedOutputs.clear()
        resolvingOutputIds.clear()
        unavailableOutputIds.clear()
        outputCallbacks.clear()
        client.close()
        super.onDestroy()
    }

    /** 将 URL 和响应文件名作为同一草稿消费，屏幕重建时不重复弹框。 */
    /**
     * 用户手动新建：外部草稿只在首次打开时使用；草稿已用完时这是一个全新任务，
     * 不能沿用此前来源页带来的请求头（即使用户随后填入同一站点的链接）。
     */
    private fun consumeIncomingDraftForUserCreate(): CreateDialogDraft {
        val draft = consumeIncomingDraft()
        if (draft.url.isBlank()) authorizationViewModel.clear()
        return draft
    }

    private fun consumeIncomingDraft(): CreateDialogDraft {
        val draft = CreateDialogDraft(incomingUrl, incomingDisplayName)
        incomingUrl = ""
        incomingDisplayName = ""
        return draft
    }

    /**
     * 新建对话将链接、文件名、目录与引擎快照收口到同一个可审查页面。
     * 剪贴板仍只在用户点击“粘贴”时读取；授权往返不会丢失已填写草稿。
     */
    private fun showCreateDialog(draft: CreateDialogDraft = CreateDialogDraft(), initialError: String? = createDialogError) {
        createDialog?.dismiss()
        val settings = viewModel.currentState.settings
        val content = layoutInflater.inflate(R.layout.dialog_create_download_task, null)
        val urlInput = content.findViewById<EditText>(R.id.download_create_url_input).apply {
            setText(draft.url)
            if (text.isNotEmpty()) setSelection(text.length)
        }
        val nameInput = content.findViewById<EditText>(R.id.download_create_name_input).apply {
            val initialName = draft.displayName.takeIf(String::isNotBlank) ?: suggestedName(draft.url).orEmpty()
            setText(initialName.take(MAX_NAME_LENGTH))
            if (text.isNotEmpty()) setSelection(text.length)
        }
        // 只有未携带草稿名时才把当前文本视为自动建议，授权往返不会覆盖用户已填写的名称。
        var autoSuggestedName = if (draft.displayName.isBlank()) nameInput.text.toString() else null
        fun synchronizeSuggestedName(rawUrl: String) {
            val currentName = nameInput.text?.toString().orEmpty()
            val mayReplace = currentName.isBlank() || currentName == autoSuggestedName
            val nextSuggestion = suggestedName(rawUrl).orEmpty().take(MAX_NAME_LENGTH)
            if (!mayReplace) return
            autoSuggestedName = nextSuggestion
            if (currentName == nextSuggestion) return
            nameInput.setText(nextSuggestion)
            if (nameInput.text.isNotEmpty()) nameInput.setSelection(nameInput.length())
        }
        urlInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(value: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(value: CharSequence?, start: Int, before: Int, count: Int) = Unit

            override fun afterTextChanged(value: Editable?) {
                // 不完整 URL 不生成通用 download 占位，待输入变为有效 HTTPS 后再回填路径文件名。
                synchronizeSuggestedName(value?.toString().orEmpty())
            }
        })
        val paste = content.findViewById<Button>(R.id.download_create_paste)
        val destinationStatus = content.findViewById<TextView>(R.id.download_create_destination_status)
        val destinationButton = content.findViewById<Button>(R.id.download_create_destination_button)
        val error = content.findViewById<TextView>(R.id.download_create_error)
        val cancel = content.findViewById<Button>(R.id.download_create_cancel)
        val submit = content.findViewById<Button>(R.id.download_create_submit)

        bindDestination(settings, destinationStatus, destinationButton)
        showCreateError(error, initialError)

        val dialog = AlertDialog.Builder(this).setView(content).create()
        createDialog = dialog
        createUrlInput = urlInput
        createNameInput = nameInput
        createDialogError = initialError

        paste.setOnClickListener {
            val value = getSystemService(ClipboardManager::class.java)?.primaryClip
                ?.takeIf { clip -> clip.itemCount > 0 }
                ?.getItemAt(0)?.text?.toString()?.trim().orEmpty()
            when {
                value.isBlank() -> toast(R.string.download_clipboard_empty)
                value.length > MAX_URL_LENGTH -> showCreateError(error, getString(R.string.download_create_url_too_long))
                else -> {
                    urlInput.setText(value)
                    urlInput.setSelection(urlInput.length())
                    showCreateError(error, null)
                }
            }
        }
        destinationButton.setOnClickListener {
            pendingDialogDraft = CreateDialogDraft(urlInput.text.toString(), nameInput.text.toString())
            folderRequestPurpose = FolderRequestPurpose.CREATE_EDIT
            dialog.dismiss()
            requestDirectory()
        }
        cancel.setOnClickListener {
            authorizationViewModel.clear()
            dialog.dismiss()
        }
        submit.setOnClickListener {
            val request = prepareCreate(urlInput.text?.toString(), nameInput.text?.toString(), error)
                ?: return@setOnClickListener
            showCreateError(error, null)
            val current = viewModel.currentState.settings
            val tree = current.destinationTreeUri
            if (tree.isNullOrBlank()) {
                pendingCreate = request
                pendingDialogDraft = CreateDialogDraft(urlInput.text.toString(), nameInput.text.toString())
                folderRequestPurpose = FolderRequestPurpose.CREATE_SUBMIT
                dialog.dismiss()
                requestDirectory()
            } else {
                setCreateBusy(true, submit, cancel, paste, destinationButton)
                createTask(request, Uri.parse(tree), current) { outcome ->
                    when (outcome) {
                        CreateOutcome.Created -> dialog.dismiss()
                        CreateOutcome.Cancelled -> setCreateBusy(false, submit, cancel, paste, destinationButton)
                        is CreateOutcome.Failed -> {
                            setCreateBusy(false, submit, cancel, paste, destinationButton)
                            showCreateError(error, outcome.message)
                        }
                    }
                }
            }
        }
        // 返回键或点击外部取消与“取消”按钮等价，来源页的认证参数随草稿一起丢弃；
        // 选择目录时对话是被代码 dismiss 而非 cancel，授权会保留到目录返回后继续创建。
        dialog.setOnCancelListener { authorizationViewModel.clear() }
        dialog.setOnDismissListener {
            if (createDialog === dialog) {
                createDialog = null
                createUrlInput = null
                createNameInput = null
                createDialogError = null
            }
        }
        dialog.show()
        styleDialog(dialog)
    }

    /**
     * 保存位置只向用户展示文件夹名；系统目录授权是实现细节，界面不提“授权/权限”。
     * 读不到文件夹名时显示“已选择”。
     */
    private fun destinationStatusText(destination: String?): String = when (destination) {
        null -> getString(R.string.download_settings_destination_unselected)
        else -> destinationDisplayName(destination) ?: getString(R.string.download_settings_destination_selected)
    }

    /** 目录状态与操作文案分开展示，避免用户在提交后才发现尚未选择保存位置。 */
    private fun bindDestination(settings: DownloadSettings, status: TextView, action: Button) {
        val destination = settings.destinationTreeUri?.takeIf(String::isNotBlank)
        val selected = destination != null
        status.text = destinationStatusText(destination)
        action.setText(
            if (selected) R.string.download_settings_destination_change
            else R.string.download_settings_destination_choose,
        )
    }

    /** 只提取 DocumentsUI 的末级显示名，不展示、记录或持久化完整 SAF URI。 */
    private fun destinationDisplayName(rawUri: String): String? = runCatching {
        DocumentsContract.getTreeDocumentId(Uri.parse(rawUri))
            .substringAfterLast(':')
            .substringAfterLast('/')
            .takeIf(String::isNotBlank)
            ?.take(MAX_DESTINATION_LABEL_LENGTH)
    }.getOrNull()

    /**
     * 提交前在 UI 进程完成同级 URL 校验与文件名规范化。
     * Provider 仍会再次校验，防止其他调用方绕过页面边界。
     */
    private fun prepareCreate(urlValue: String?, nameValue: String?, errorView: TextView): PendingCreate? {
        val url = validatedUrl(urlValue, errorView) ?: return null
        val displayName = nameValue?.trim()?.takeIf(String::isNotBlank)
            ?.let(DownloadFileNamePolicy::normalizeUserProvided)
            ?: DownloadFileNamePolicy.suggest(null, url, null)
        return PendingCreate(
            url = url.toString(),
            displayName = displayName,
            requestHeaders = authorizationViewModel.headersFor(url.toString()),
        )
    }

    /** 创建请求进行时锁定所有可改变草稿的操作，防止重复入队。 */
    private fun setCreateBusy(busy: Boolean, submit: Button, cancel: Button, paste: Button, destination: Button) {
        submit.isEnabled = !busy
        cancel.isEnabled = !busy
        paste.isEnabled = !busy
        destination.isEnabled = !busy
        createUrlInput?.isEnabled = !busy
        createNameInput?.isEnabled = !busy
        submit.setText(if (busy) R.string.download_create_submitting else R.string.download_create_action)
    }

    /** 错误保留在对话内，用户可就地修正，不会因短暂 Toast 丢失失败上下文。 */
    private fun showCreateError(view: TextView, message: String?) {
        createDialogError = message
        view.text = message.orEmpty()
        view.visibility = if (message.isNullOrBlank()) View.GONE else View.VISIBLE
    }

    /** 新建与引擎设置对话使用同一宽度和透明系统外壳。 */
    private fun styleDialog(dialog: AlertDialog) {
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.setLayout(
            min(resources.displayMetrics.widthPixels - dp(32), dp(420)),
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
    }

    /**
     * 完整设置对话编辑新任务的默认值，不回写已创建任务的独立规格。
     * 连接数和同时任务数分属传输层与调度层，因此使用两条常驻可见的句式输入。
     */
    // 每次打开设置都刷新唯一所有者的值，不拿其他页面修改前的缓存填充表单。
    private fun showSettingsDialog() {
        lifecycleScope.launch {
            viewModel.reloadSettings().await().onSuccess(::showSettingsDialog)
                .onFailure { toast(R.string.download_settings_unavailable) }
        }
    }

    private fun showSettingsDialog(current: DownloadSettings) {
        val content = layoutInflater.inflate(R.layout.dialog_download_settings, null)
        val connections = content.findViewById<EditText>(R.id.download_settings_connections_input).apply {
            setText(current.parallelConnections.toString())
            setSelectAllOnFocus(true)
        }
        val simultaneous = content.findViewById<EditText>(R.id.download_settings_tasks_input).apply {
            setText(current.maxConcurrentDownloads.toString())
            setSelectAllOnFocus(true)
        }
        val wifiOnly = content.findViewById<Switch>(R.id.download_settings_wifi_only).apply {
            isChecked = current.wifiOnly
        }
        val overwrite = content.findViewById<Switch>(R.id.download_settings_overwrite).apply {
            isChecked = current.overwriteExisting
        }
        val folder = content.findViewById<Button>(R.id.download_settings_destination_button)
        val folderStatus = content.findViewById<TextView>(R.id.download_settings_destination_status)
        val sortGroup = content.findViewById<RadioGroup>(R.id.download_settings_sort_group)
        val runningFirst = content.findViewById<RadioButton>(R.id.download_settings_sort_running)
        val queuedFirst = content.findViewById<RadioButton>(R.id.download_settings_sort_queued)
        val cancel = content.findViewById<Button>(R.id.download_settings_cancel)
        val save = content.findViewById<Button>(R.id.download_settings_save)

        // 目录状态与操作文案分开，不再用一个长按钮同时承担两种信息。
        val destinationSelected = !current.destinationTreeUri.isNullOrBlank()
        folderStatus.text = destinationStatusText(current.destinationTreeUri?.takeIf(String::isNotBlank))
        folder.setText(
            if (destinationSelected) R.string.download_settings_destination_change
            else R.string.download_settings_destination_choose,
        )
        folder.setOnClickListener {
            folderRequestPurpose = FolderRequestPurpose.SETTINGS
            requestDirectory()
        }
        sortGroup.check(if (current.activeSortOrder == DownloadActiveSortOrder.RUNNING_FIRST) runningFirst.id else queuedFirst.id)

        val dialog = AlertDialog.Builder(this)
            .setView(content)
            .create()
        cancel.setOnClickListener { dialog.dismiss() }
        save.setOnClickListener {
            val threads = connections.text?.toString()?.toIntOrNull()
            val tasks = simultaneous.text?.toString()?.toIntOrNull()
            if (threads !in DownloadThreadPolicy.MIN_CONNECTIONS..DownloadThreadPolicy.MAX_CONNECTIONS ||
                tasks !in DownloadConcurrencyPolicy.MIN_DOWNLOADS..DownloadConcurrencyPolicy.MAX_DOWNLOADS
            ) {
                toast(R.string.download_engine_settings_invalid)
                return@setOnClickListener
            }
            // 点击时固定本轮输入；后台提交不读取可能继续编辑的 View 文本。
            val operation = viewModel.saveSettings(
                viewModel.currentState.settings.copy(
                    parallelConnections = requireNotNull(threads),
                    maxConcurrentDownloads = requireNotNull(tasks),
                    wifiOnly = wifiOnly.isChecked,
                    overwriteExisting = overwrite.isChecked,
                    activeSortOrder = if (sortGroup.checkedRadioButtonId == queuedFirst.id) {
                        DownloadActiveSortOrder.QUEUED_FIRST
                    } else DownloadActiveSortOrder.RUNNING_FIRST,
                ),
            )
            // 写入期间禁止重复提交，失败后保留原对话框供用户重试。
            save.isEnabled = false
            lifecycleScope.launch {
                // Deferred 不捕获 Activity，页面只在自身存活时呈现提交结果。
                if (operation.await().isSuccess) {
                    toast(R.string.download_settings_saved)
                    dialog.dismiss()
                } else {
                    save.isEnabled = true
                    toast(R.string.download_settings_unavailable)
                }
            }
        }
        dialog.show()
        styleDialog(dialog)
    }

    /**
     * 目录权限始终交给系统 DocumentsUI，本应用不申请全盘文件访问权限。
     * 读写与可持久化标志一并请求，结果返回后仍会再验证。
     */
    private fun requestDirectory() {
        directoryLauncher.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(FLAG_GRANT_READ_URI_PERMISSION or FLAG_GRANT_WRITE_URI_PERMISSION or FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        })
    }

    /**
     * SAF 结果只接受 content URI 和可持久化写授权，任一条件缺失都不创建任务。
     * 设置模式只更新目录；创建模式则在落盘成功后恢复一次待办请求。
     */
    private fun handleDirectoryResult(resultCode: Int, data: Intent?) {
        if (resultCode != RESULT_OK || data?.data == null) {
            resumeCreateAfterDirectoryResult(getString(R.string.download_create_directory_required))
            return
        }
        val tree = requireNotNull(data.data)
        if (tree.scheme != "content" || !persistGrant(tree, data.flags)) {
            toast(R.string.download_destination_permission_failed)
            resumeCreateAfterDirectoryResult(getString(R.string.download_destination_permission_failed))
            return
        }
        // 持久授权已验证后才记录待保存 URI，重建不会绕过系统授权检查。
        pendingDirectoryUri = tree.toString()
        saveDirectorySelection(tree)
    }

    /** 保存目录是幂等写入；销毁只取消界面等待，重建后根据已持久授权继续这一操作。 */
    private fun saveDirectorySelection(tree: Uri) {
        lifecycleScope.launch {
            val loaded = viewModel.reloadSettings().await().getOrElse {
                toast(R.string.download_settings_unavailable)
                return@launch
            }
            // 保存目录只覆盖这一项，其他设置使用刚从 Provider 读取的值。
            val updated = loaded.copy(destinationTreeUri = tree.toString())
            if (viewModel.saveSettings(updated).await().isFailure) {
                toast(R.string.download_settings_unavailable)
                resumeCreateAfterDirectoryResult(getString(R.string.download_settings_unavailable))
                return@launch
            }
            // 确认保存后消费恢复标记，再处理创建用途，避免并行显示重复草稿。
            pendingDirectoryUri = null
            completeDirectorySelection(tree, updated)
        }
    }

    // 只有目录配置保存成功后才能按原用途继续，失败仍留在可重试状态。
    private fun completeDirectorySelection(tree: Uri, updated: DownloadSettings) {
        when (folderRequestPurpose) {
            FolderRequestPurpose.CREATE_SUBMIT -> {
                val request = pendingCreate
                val draft = pendingDialogDraft
                clearDirectoryCreateState()
                if (request == null) {
                    draft?.let { showCreateDialog(it, getString(R.string.download_create_failed)) }
                    return
                }
                createTask(request, tree, updated) { outcome ->
                    when (outcome) {
                        CreateOutcome.Created -> Unit
                        CreateOutcome.Cancelled -> showCreateDialog(draft ?: CreateDialogDraft(request.url, request.displayName))
                        is CreateOutcome.Failed -> showCreateDialog(
                            draft ?: CreateDialogDraft(request.url, request.displayName), outcome.message,
                        )
                    }
                }
            }
            FolderRequestPurpose.CREATE_EDIT -> {
                val draft = pendingDialogDraft ?: CreateDialogDraft()
                clearDirectoryCreateState()
                showCreateDialog(draft)
            }
            FolderRequestPurpose.SETTINGS -> {
                folderRequestPurpose = FolderRequestPurpose.SETTINGS
                toast(R.string.download_folder_updated)
            }
        }
    }

    /**
     * 选择器取消或授权失败时恢复草稿，而不是静默丢弃用户已输入的链接。
     * 设置页的目录选择不属于新建流程，取消时保持原设置。
     */
    private fun resumeCreateAfterDirectoryResult(message: String) {
        if (folderRequestPurpose == FolderRequestPurpose.SETTINGS) return
        val draft = pendingDialogDraft ?: pendingCreate?.let { CreateDialogDraft(it.url, it.displayName) } ?: CreateDialogDraft()
        clearDirectoryCreateState()
        showCreateDialog(draft, message)
    }

    private fun clearDirectoryCreateState() {
        pendingCreate = null
        pendingDialogDraft = null
        folderRequestPurpose = FolderRequestPurpose.SETTINGS
    }

    /**
     * UI 通过跨进程稳定 Bundle 合同创建任务，不把下载引擎实现类泄漏到页面。
     * 每任务连接数、网络限制和覆盖策略在入队时快照，后续全局设置不改写它。
     */
    private fun createTask(
        request: PendingCreate,
        tree: Uri,
        settings: DownloadSettings,
        allowExistingTask: Boolean = false,
        fileAction: FileConflictAction? = null,
        onComplete: (CreateOutcome) -> Unit,
    ) {
        client.create(
            CreateDownloadTaskRequest(
                url = request.url,
                destinationUri = tree.toString(),
                destinationMode = DownloadDestinationMode.TREE,
                displayName = request.displayName,
                mimeType = URLConnection.guessContentTypeFromName(request.displayName) ?: "application/octet-stream",
                parallelConnections = settings.parallelConnections,
                wifiOnly = settings.wifiOnly,
                grantFlags = FLAG_GRANT_WRITE_URI_PERMISSION or FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
                // Provider 只接受本次对话确认的覆盖选择，全局设置只决定按钮默认焦点。
                allowExistingTask = allowExistingTask,
                fileConflictConfirmed = fileAction != null,
                overwriteExisting = fileAction == FileConflictAction.OVERWRITE,
                // 只含与本链接绑定的来源页快照；手动新建或改过链接时为空。
                requestHeaders = request.requestHeaders,
            ),
        ) { result ->
            if (result.getBoolean(DownloadTaskContract.RESULT_OK, false)) {
                authorizationViewModel.clear()
                showCreatedFeedback(request.displayName)
                selectFilter(DownloadFilter.ACTIVE)
                refresh()
                onComplete(CreateOutcome.Created)
            } else if (result.getString(DownloadTaskContract.RESULT_ERROR_CODE) == DownloadFailureCode.CONFLICT) {
                val taskStatus = result.getString(DownloadTaskContract.RESULT_EXISTING_TASK_STATUS)
                val fileExists = result.getBoolean(DownloadTaskContract.RESULT_EXISTING_FILE, false)
                when {
                    taskStatus != null && !allowExistingTask -> showExistingTaskConflict(taskStatus) { continueCreate ->
                        if (continueCreate) createTask(request, tree, settings, true, fileAction, onComplete)
                        else onComplete(CreateOutcome.Cancelled)
                    }
                    // 与 Provider 判定一致：已确认继续的终态记录不再拦截，转入下方的同名文件确认。
                    taskStatus != null && taskStatus in ACTIVE_DOWNLOAD_STATUSES ->
                        showExistingTaskConflict(taskStatus) { onComplete(CreateOutcome.Cancelled) }
                    fileExists && fileAction == null -> showFileConflict(request.displayName, settings) { selected ->
                        if (selected == null) onComplete(CreateOutcome.Cancelled)
                        else createTask(request, tree, settings, allowExistingTask, selected, onComplete)
                    }
                    else -> onComplete(CreateOutcome.Failed(getString(R.string.download_create_failed)))
                }
            } else {
                // 只按错误码选择本地化文案；Provider 的 RESULT_ERROR_MESSAGE 仅用于日志，不随界面语言切换。
                val messageRes = DownloadFailureMessages.messageFor(
                    result.getString(DownloadTaskContract.RESULT_ERROR_CODE),
                    R.string.download_create_failed,
                )
                onComplete(CreateOutcome.Failed(getString(messageRes)))
            }
        }
    }

    /** 已有活动任务不允许并行创建相同来源与目录；终态记录需用户明确继续。 */
    private fun showExistingTaskConflict(status: String, onDecision: (Boolean) -> Unit) {
        val active = status in ACTIVE_DOWNLOAD_STATUSES
        val builder = AlertDialog.Builder(this)
            .setTitle(R.string.download_existing_task_title)
            .setMessage(getString(
                if (active) R.string.download_existing_task_active_message
                else R.string.download_existing_task_terminal_message,
                statusLabel(status),
            ))
            .setOnCancelListener { onDecision(false) }
        if (active) {
            builder.setPositiveButton(R.string.download_existing_task_acknowledge) { _, _ -> onDecision(false) }
        } else {
            builder.setPositiveButton(R.string.download_existing_task_continue) { _, _ -> onDecision(true) }
                .setNegativeButton(R.string.download_conflict_cancel) { _, _ -> onDecision(false) }
        }
        builder.show()
    }

    /** 三个动作只决定本次任务的覆盖位；关闭对话框不会隐式使用全局覆盖设置。 */
    private fun showFileConflict(
        displayName: String,
        settings: DownloadSettings,
        onDecision: (FileConflictAction?) -> Unit,
    ) {
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.download_existing_file_title)
            .setMessage(getString(R.string.download_existing_file_message, displayName))
            .setPositiveButton(R.string.download_conflict_overwrite) { _, _ -> onDecision(FileConflictAction.OVERWRITE) }
            .setNeutralButton(R.string.download_conflict_auto_rename) { _, _ -> onDecision(FileConflictAction.RENAME) }
            .setNegativeButton(R.string.download_conflict_cancel) { _, _ -> onDecision(null) }
            .setOnCancelListener { onDecision(null) }
            .create()
        // 系统标准对话框自带窗口背景，不能套用自定义布局的透明外壳，否则正文会直接叠在下层弹框上。
        dialog.show()
        // 设置只决定键盘/遥控器的初始焦点，不跳过覆盖前的明确确认。
        dialog.getButton(if (settings.overwriteExisting) AlertDialog.BUTTON_POSITIVE else AlertDialog.BUTTON_NEUTRAL)
            .requestFocus()
    }

    /**
     * 只持久化系统选择器实际返回的权限，不会主动扩大读写范围。
     * 无写权限或无可持久化标志时返回 false，由上层终止任务创建。
     */
    private fun persistGrant(uri: Uri, resultFlags: Int): Boolean = runCatching {
        val granted = resultFlags and (FLAG_GRANT_READ_URI_PERMISSION or FLAG_GRANT_WRITE_URI_PERMISSION)
        if (granted and FLAG_GRANT_WRITE_URI_PERMISSION == 0 || resultFlags and FLAG_GRANT_PERSISTABLE_URI_PERMISSION == 0) return false
        contentResolver.takePersistableUriPermission(uri, granted)
        true
    }.getOrDefault(false)

    /** URL 在进入 Provider 前执行长度和 HTTPS 用途校验，失败值不会降级为其他协议。 */
    private fun validatedUrl(value: String?, errorView: TextView): java.net.URI? {
        val raw = value?.trim().orEmpty()
        if (raw.length > MAX_URL_LENGTH) {
            showCreateError(errorView, getString(R.string.download_create_url_too_long))
            return null
        }
        return runCatching { DownloadUrlPolicy.requireFor(DownloadUse.IN_APP, raw) }
            .onFailure { showCreateError(errorView, getString(R.string.download_in_app_https_only)) }
            .getOrNull()
    }

    /** 每次刷新都从 Provider 取摘要，列表不缓存 URL、目标或授权头。 */
    private fun refresh() = client.query { result ->
        // 瞬时 IPC 失败保留上一份列表，不能显示成“没有下载”或清空当前选择。
        result.onSuccess(viewModel::submitRows).onFailure { toast(R.string.download_list_unavailable) }
    }

    /** 筛选只改变当前列表投影，不改变引擎中的任务状态。 */
    private fun selectFilter(value: DownloadFilter) {
        viewModel.selectFilter(value)
    }

    /**
     * 渲染先根据状态分组，再应用用户的活动任务排序偏好。
     * 底部角标始终使用全量摘要计算，不受当前筛选列表影响。
     */
    private fun render(state: DownloadManagementState) {
        latestState = state
        // 未读到设置时禁止创建；用户仍可通过设置入口重试 IPC。
        newButton.isEnabled = state.settingsReady
        val completedIds = state.allRows.asSequence()
            .filter { it.status == "COMPLETED" }
            .map(DownloadTaskRow::taskId)
            .toSet()
        // 缓存只跟随当前完成记录，删除或重试后不保留旧 URI。
        resolvedOutputs.keys.retainAll(completedIds)
        unavailableOutputIds.retainAll(completedIds)
        emptyContainer.visibility = if (state.visibleRows.isEmpty()) View.VISIBLE else View.GONE
        list.visibility = if (state.visibleRows.isEmpty()) View.GONE else View.VISIBLE
        empty.setText(state.filter.emptyText)
        emptyHint.setText(state.filter.emptyHint)
        emptyIcon.setImageResource(state.filter.emptyIcon)
        // 只有“进行中”的空状态直接提供新建入口，其余分类引导用户回到对应操作。
        emptyAction.visibility = if (state.filter == DownloadFilter.ACTIVE) View.VISIBLE else View.GONE
        emptyAction.isEnabled = state.settingsReady
        taskAdapter.submitRows(state.visibleRows)

        val queued = state.allRows.count { it.status == "QUEUED" }
        val running = state.allRows.count { it.status == "RUNNING" || it.status == "COPYING" }
        summaryContainer.visibility = if (queued + running > 0) View.VISIBLE else View.GONE
        summary.text = getString(R.string.download_active_summary_format, running, queued)
        // 合计速度只累加运行中任务的瞬时值，为 0 时隐藏，避免排队阶段显示“0 B/s”。
        val totalSpeed = state.allRows.filter { it.status in ACTIVE_DOWNLOAD_STATUSES }.sumOf { it.bytesPerSecond }
        summarySpeed.visibility = if (totalSpeed > 0) View.VISIBLE else View.GONE
        summarySpeed.text = getString(R.string.download_speed_format, DownloadDisplayFormatter.formatBytes(totalSpeed))
        activeButton.setBadgeCount(queued + running)
        completedButton.setBadgeCount(state.allRows.count { it.status == "COMPLETED" })
        failedButton.setBadgeCount(state.allRows.count { it.status == "FAILED" || it.status == "CANCELLED" })
        activeButton.isSelected = state.filter == DownloadFilter.ACTIVE
        completedButton.isSelected = state.filter == DownloadFilter.COMPLETED
        failedButton.isSelected = state.filter == DownloadFilter.FAILED
    }

    /**
     * Adapter 持续复用并只替换行快照，进度刷新不会重置 ListView 的滚动与复用状态。
     * 行复用时每次重绑进度和点击回调，避免引用上一个任务。
     */
    private inner class TaskAdapter : BaseAdapter() {
        private var rows: List<DownloadTaskRow> = emptyList()

        fun submitRows(updated: List<DownloadTaskRow>) {
            rows = updated
            notifyDataSetChanged()
        }

        override fun getCount(): Int = rows.size
        override fun getItem(position: Int): DownloadTaskRow = rows[position]
        override fun getItemId(position: Int): Long = getItem(position).taskId.hashCode().toLong()

        override fun getView(position: Int, reusable: View?, parent: ViewGroup): View {
            val view = reusable ?: LayoutInflater.from(parent.context)
                .inflate(R.layout.item_download_task, parent, false).also { created ->
                    created.tag = TaskViewHolder(
                        created.findViewById(R.id.download_task_icon),
                        created.findViewById(R.id.download_task_title),
                        created.findViewById(R.id.download_task_status),
                        created.findViewById(R.id.download_task_size),
                        created.findViewById(R.id.download_task_percent),
                        created.findViewById(R.id.download_task_detail),
                        created.findViewById(R.id.download_task_action),
                        created.findViewById(R.id.download_task_progress),
                    )
                }
            val holder = view.tag as TaskViewHolder
            val row = getItem(position)
            val completed = row.status == "COMPLETED"
            val active = row.status in ACTIVE_DOWNLOAD_STATUSES
            val fileType = DownloadFileType.classify(row.displayName, row.mimeType)
            holder.icon.setImageResource(fileType.icon)
            holder.title.text = row.displayName
            holder.status.text = statusLabel(row.status)
            holder.status.setTextColor(statusColor(row.status))
            // 与当前标签页重复的状态不在行内显示；朗读文本仍保留完整状态。
            holder.status.visibility =
                if (DownloadStatusLabelPolicy.showsStatus(row.status, latestState.filter)) View.VISIBLE else View.GONE
            holder.size.text = sizeText(row)
            val percent = DownloadDisplayFormatter.percent(row.bytesDownloaded, row.totalBytes)
            holder.percent.visibility = if (active && percent != null) View.VISIBLE else View.GONE
            holder.percent.text = percent?.let { getString(R.string.download_percent_format, it) }.orEmpty()
            val detail = when {
                completed -> resolvedOutputs[row.taskId]?.displayPath ?: getString(
                    if (row.taskId in unavailableOutputIds) R.string.download_path_unavailable
                    else R.string.download_path_resolving,
                )
                else -> detailText(row)
            }
            holder.detail.text = detail
            holder.detail.visibility = if (detail.isBlank()) View.GONE else View.VISIBLE
            // 失败原因使用错误色，与普通速度/路径信息区分。
            val failed = row.status == "FAILED"
            holder.detail.setTextColor(
                if (failed) getColor(R.color.download_status_error) else getColor(R.color.text_secondary),
            )
            // 原因是完整句子，允许两行并尾部省略；路径仍单行中间省略以保留文件名。
            holder.detail.maxLines = if (failed) 2 else 1
            holder.detail.ellipsize = if (failed) TextUtils.TruncateAt.END else TextUtils.TruncateAt.MIDDLE
            holder.progress.visibility = if (active) View.VISIBLE else View.GONE
            holder.progress.bind(row.bytesDownloaded, row.totalBytes, row.segmentBytes, row.activeConnections)
            // 主操作按状态只保留一个：活动任务取消、失败任务重试、完成任务打开更多菜单。
            holder.action.setImageResource(
                when {
                    completed -> R.drawable.ic_more_vert
                    active -> R.drawable.ic_close
                    else -> R.drawable.ic_reload
                },
            )
            holder.action.contentDescription = getString(
                when {
                    completed -> R.string.download_more_actions_description
                    active -> R.string.download_cancel_action_description
                    else -> R.string.download_retry_action_description
                },
                row.displayName,
            )
            holder.action.setOnClickListener {
                when (row.status) {
                    "COMPLETED" -> showCompletedActions(row)
                    in ACTIVE_DOWNLOAD_STATUSES -> taskCall(DownloadTaskContract.METHOD_CANCEL, row.taskId)
                    else -> taskCall(DownloadTaskContract.METHOD_RETRY, row.taskId)
                }
            }
            // 整行朗读顺序：类别、文件名、状态与进度，再由操作按钮单独说明动作。
            view.contentDescription = listOfNotNull(
                getString(fileType.label),
                row.displayName,
                statusLabel(row.status),
                holder.size.text.toString().takeIf(String::isNotBlank),
                holder.percent.text.toString().takeIf { active && it.isNotBlank() },
                detail.takeIf { !completed && it.isNotBlank() },
            ).joinToString(", ")
            if (completed) {
                ensureCompletedOutput(row)
            }
            return view
        }
    }

    /** 大小列：完成项显示最终大小，活动项显示“已下载 / 总量”，失败项显示已下载量。 */
    private fun sizeText(row: DownloadTaskRow): String {
        val downloaded = DownloadDisplayFormatter.formatBytes(row.bytesDownloaded)
        return when {
            row.status == "COMPLETED" -> downloaded
            row.totalBytes > 0 && row.status in ACTIVE_DOWNLOAD_STATUSES ->
                "$downloaded / ${DownloadDisplayFormatter.formatBytes(row.totalBytes)}"
            row.bytesDownloaded > 0 -> downloaded
            else -> ""
        }
    }

    /**
     * 详情行：活动任务组合速度、剩余时间和活动连接数；失败任务显示本地化原因。
     * 只有引擎明确标记的部分文件风险才显示警告，UI 不自行推断文件完整性。
     */
    private fun detailText(row: DownloadTaskRow): String {
        val parts = mutableListOf<String>()
        if (row.status in ACTIVE_DOWNLOAD_STATUSES) {
            if (row.bytesPerSecond > 0) parts += getString(R.string.download_speed_format, DownloadDisplayFormatter.formatBytes(row.bytesPerSecond))
            if (row.etaSeconds >= 0 && row.bytesPerSecond > 0) parts += getString(R.string.download_eta_format, formatDuration(row.etaSeconds))
            if (row.activeConnections > 1) parts += getString(R.string.download_connections_format, row.activeConnections)
            if (row.status == "QUEUED" && parts.isEmpty()) parts += getString(R.string.download_queued_hint)
        } else if (row.status == "FAILED") {
            parts += getString(DownloadFailureMessages.reasonFor(row.failureCode) ?: R.string.download_reason_unknown)
        }
        if (row.partialPossible) parts += getString(R.string.download_partial_possible_short)
        return parts.joinToString(" · ")
    }

    /** 状态色：活动用主题色，完成用成功色，失败用错误色，取消用次要文字色。 */
    private fun statusColor(status: String): Int = when (status) {
        in ACTIVE_DOWNLOAD_STATUSES -> themeColor(R.attr.appPrimaryColor)
        "COMPLETED" -> getColor(R.color.download_status_success)
        "CANCELLED" -> getColor(R.color.text_secondary)
        else -> getColor(R.color.download_status_error)
    }

    /** Provider 的稳定状态码统一映射为本地化文案，未知值按失败处理。 */
    private fun statusLabel(status: String): String = getString(when (status) {
        "QUEUED" -> R.string.download_status_queued
        "RUNNING" -> R.string.download_status_running
        "COPYING" -> R.string.download_status_copying
        "COMPLETED" -> R.string.download_filter_completed
        "CANCELLED" -> R.string.download_status_cancelled
        else -> R.string.download_filter_failed
    })

    /**
     * 单任务菜单根据服务端状态生成，活动任务不提供删除入口。
     * 删除文件与仅删除记录分成两个明确选项，且都经过确认对话。
     */
    private fun showTaskActions(row: DownloadTaskRow) {
        val actions = buildList {
            when (row.status) {
                in ACTIVE_DOWNLOAD_STATUSES -> add(Action.CANCEL)
                else -> add(Action.RETRY)
            }
            if (row.status !in ACTIVE_DOWNLOAD_STATUSES) { add(Action.DELETE_RECORD); add(Action.DELETE_FILE) }
        }
        AlertDialog.Builder(this).setTitle(row.displayName)
            .setItems(actions.map { getString(it.label) }.toTypedArray()) { _, which ->
                when (actions[which]) {
                    Action.CANCEL -> taskCall(DownloadTaskContract.METHOD_CANCEL, row.taskId)
                    Action.RETRY -> taskCall(DownloadTaskContract.METHOD_RETRY, row.taskId)
                    Action.DELETE_RECORD -> confirmDelete(listOf(row), false)
                    Action.DELETE_FILE -> confirmDelete(listOf(row), true)
                }
            }.show()
    }

    /**
     * 完成项菜单集中提供打开、分享、路径与删除；删除仍区分“仅记录”与“连同文件”，并经过确认。
     * 行按钮与长按共用此菜单，用户无需记住两套入口。
     */
    private fun showCompletedActions(row: DownloadTaskRow) {
        val actions = CompletedAction.entries
        AlertDialog.Builder(this)
            .setTitle(row.displayName)
            .setItems(actions.map { getString(it.label) }.toTypedArray()) { _, which ->
                when (actions[which]) {
                    CompletedAction.OPEN -> openCompletedOutput(row)
                    CompletedAction.SHARE -> shareCompletedOutput(row)
                    CompletedAction.COPY_PATH -> copyCompletedPath(row)
                    CompletedAction.OPEN_LOCATION -> openCompletedLocation(row)
                    CompletedAction.DELETE_RECORD -> confirmDelete(listOf(row), deleteFile = false)
                    CompletedAction.DELETE_FILE -> confirmDelete(listOf(row), deleteFile = true)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * 批量操作仅针对当前筛选快照，对话打开后不自动吸收后续新任务。
     * 不同状态只暴露合法动作，例如已完成任务不显示“重试”。
     * 分类与任务数单独展示，避免用户把动作范围误解为只影响可见行。
     */
    private fun showBatchActions() {
        val rows = latestState.allRows.filter(latestState.filter::matches)
        if (rows.isEmpty()) { toast(R.string.download_no_batch_tasks); return }
        val actions = when (latestState.filter) {
            DownloadFilter.ACTIVE -> listOf(BatchAction.CANCEL)
            DownloadFilter.COMPLETED -> listOf(BatchAction.REDOWNLOAD, BatchAction.DELETE_RECORD, BatchAction.DELETE_FILE)
            DownloadFilter.FAILED -> listOf(BatchAction.RETRY, BatchAction.DELETE_RECORD, BatchAction.DELETE_FILE)
        }
        val content = layoutInflater.inflate(R.layout.dialog_download_batch_actions, null)
        val container = content.findViewById<LinearLayout>(R.id.download_batch_actions_container)
        content.findViewById<TextView>(R.id.download_batch_summary).text = getString(
            R.string.download_batch_summary,
            getString(latestState.filter.label),
            resources.getQuantityString(R.plurals.download_batch_task_count, rows.size, rows.size),
        )
        val dialog = AlertDialog.Builder(this).setView(content).create()
        actions.forEachIndexed { index, action ->
            val item = layoutInflater.inflate(R.layout.item_download_batch_action, container, false)
            val title = item.findViewById<TextView>(R.id.download_batch_action_title)
            val description = item.findViewById<TextView>(R.id.download_batch_action_description)
            val actionDescription = getString(action.description, rows.size)
            title.setText(action.label)
            description.text = actionDescription
            item.findViewById<ImageView>(R.id.download_batch_action_icon).apply {
                setImageResource(action.icon)
                imageTintList = ColorStateList.valueOf(
                    if (action.deletesFiles) themeColor(android.R.attr.colorError)
                    else themeColor(R.attr.appPrimaryColor),
                )
            }
            if (action.deletesFiles) title.setTextColor(themeColor(android.R.attr.colorError))
            item.contentDescription = getString(
                R.string.download_batch_action_accessibility,
                getString(action.label),
                actionDescription,
            )
            item.setOnClickListener {
                dialog.dismiss()
                performBatchAction(action, rows)
            }
            container.addView(item)
            if (index < actions.lastIndex) container.addView(View(this).apply {
                setBackgroundColor(getColor(R.color.divider))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
                    marginStart = dp(12)
                    marginEnd = dp(12)
                }
            })
        }
        content.findViewById<Button>(R.id.download_batch_close).setOnClickListener { dialog.dismiss() }
        dialog.show()
        styleDialog(dialog)
    }

    /** 视觉层只选择动作，批处理命令与二次删除确认仍复用原有执行边界。 */
    private fun performBatchAction(action: BatchAction, rows: List<DownloadTaskRow>) {
        when (action) {
            BatchAction.CANCEL -> runBatch(DownloadTaskContract.METHOD_CANCEL, rows)
            BatchAction.RETRY -> runBatch(DownloadTaskContract.METHOD_RETRY, rows)
            BatchAction.REDOWNLOAD -> runBatch(DownloadTaskContract.METHOD_REDOWNLOAD, rows)
            BatchAction.DELETE_RECORD -> confirmDelete(rows, false)
            BatchAction.DELETE_FILE -> confirmDelete(rows, true)
        }
    }

    /** 所有删除路径在调用 Provider 前二次确认，并告知 SAF 文件可能仍保留。 */
    private fun confirmDelete(rows: List<DownloadTaskRow>, deleteFile: Boolean) {
        AlertDialog.Builder(this)
            .setMessage(if (deleteFile) R.string.download_delete_file_confirm else R.string.download_delete_record_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val method = if (deleteFile) DownloadTaskContract.METHOD_DELETE_FILE_AND_RECORD
                else DownloadTaskContract.METHOD_DELETE_RECORD
                // 单条删除直接核对结果，不能把失败误报为“批量操作完成”。
                if (rows.size == 1) taskCall(method, rows.single().taskId) else runBatch(method, rows)
            }.show()
    }

    /**
     * 批量命令串行执行，避免在 Provider 的单写入通道上制造并发竞争。
     * 所有快照行处理完成后才统一刷新，中间回调不重排待处理集合。
     */
    private fun runBatch(method: String, rows: List<DownloadTaskRow>, index: Int = 0) {
        if (index >= rows.size) { toast(R.string.download_batch_complete); refresh(); return }
        client.callAsync(method, Bundle().apply { putString(DownloadTaskContract.EXTRA_TASK_ID, rows[index].taskId) }) {
            runBatch(method, rows, index + 1)
        }
    }

    /** 列表绑定时只预取当前可见完成项，失败后不在每次 getView 中循环请求。 */
    private fun ensureCompletedOutput(row: DownloadTaskRow) {
        if (row.taskId in resolvedOutputs || row.taskId in resolvingOutputIds || row.taskId in unavailableOutputIds) return
        resolveCompletedOutput(row.taskId) { }
    }

    /**
     * 文件 URI 只由 Provider 在当前交互中解析，缓存随 Activity 销毁。
     * 同一任务的绑定、点击和长按共用一次请求，避免并发读取目标信息。
     */
    private fun resolveCompletedOutput(taskId: String, callback: (ResolvedDownloadOutput?) -> Unit) {
        resolvedOutputs[taskId]?.let { callback(it); return }
        outputCallbacks.getOrPut(taskId, ::mutableListOf) += callback
        if (!resolvingOutputIds.add(taskId)) return
        client.callAsync(DownloadTaskContract.METHOD_RESOLVE_OUTPUT, Bundle().apply {
            putString(DownloadTaskContract.EXTRA_TASK_ID, taskId)
        }) { response ->
            val output = response.takeIf { it.getBoolean(DownloadTaskContract.RESULT_OK, false) }
                ?.let { result ->
                    val uri = result.getString(DownloadTaskContract.RESULT_DESTINATION_URI)
                    val path = result.getString(DownloadTaskContract.RESULT_DISPLAY_PATH)
                    if (uri.isNullOrBlank() || path.isNullOrBlank()) null else ResolvedDownloadOutput(
                        fileUri = uri,
                        directoryUri = result.getString(DownloadTaskContract.RESULT_DIRECTORY_URI),
                        displayPath = path,
                        mimeType = result.getString(DownloadTaskContract.RESULT_MIME_TYPE),
                    )
                }
            resolvingOutputIds -= taskId
            if (output == null) {
                unavailableOutputIds += taskId
                AppLogger.info(
                    "Download output resolve failed: ${response.getString(DownloadTaskContract.RESULT_ERROR_CODE).orEmpty()}"
                )
            } else {
                unavailableOutputIds -= taskId
                resolvedOutputs[taskId] = output
            }
            outputCallbacks.remove(taskId).orEmpty().forEach { it(output) }
            taskAdapter.notifyDataSetChanged()
        }
    }

    /** APK 需要系统对当前来源单独授权；普通文件直接进入 ACTION_VIEW。 */
    private fun openCompletedOutput(row: DownloadTaskRow) = openCompletedOutput(row.taskId, row.displayName)

    private fun openCompletedOutput(taskId: String, displayName: String) {
        unavailableOutputIds -= taskId
        resolveCompletedOutput(taskId) { output ->
            if (output == null) {
                toast(R.string.download_open_failed)
                return@resolveCompletedOutput
            }
            if (output.isApk(displayName) &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                !packageManager.canRequestPackageInstalls()
            ) {
                pendingApkTaskId = taskId
                pendingApkDisplayName = displayName
                toast(R.string.download_apk_permission_required)
                val settings = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:$packageName"),
                )
                runCatching { unknownSourcesLauncher.launch(settings) }.onFailure {
                    pendingApkTaskId = null
                    pendingApkDisplayName = null
                    toast(R.string.download_apk_permission_denied)
                }
                return@resolveCompletedOutput
            }
            launchOutput(displayName, output)
        }
    }

    /** 隐式 Intent 同时放入 data 和 ClipData，确保外部打开器取得本次临时读权限。 */
    private fun launchOutput(displayName: String, output: ResolvedDownloadOutput) {
        val uri = Uri.parse(output.fileUri)
        val mimeType = if (output.isApk(displayName)) APK_MIME_TYPE
        else output.mimeType ?: URLConnection.guessContentTypeFromName(displayName) ?: BINARY_MIME_TYPE
        val open = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            clipData = ClipData.newRawUri(displayName, uri)
            addFlags(FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(open) }.onFailure {
            AppLogger.info("Download output open failed: no compatible activity")
            toast(R.string.download_open_failure_no_handler)
        }
    }

    /** 分享只授予接收方本次临时读权限，不暴露目录树授权。 */
    private fun shareCompletedOutput(row: DownloadTaskRow) {
        unavailableOutputIds -= row.taskId
        resolveCompletedOutput(row.taskId) { output ->
            if (output == null) return@resolveCompletedOutput toast(R.string.download_open_failed)
            val uri = Uri.parse(output.fileUri)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = output.mimeType ?: URLConnection.guessContentTypeFromName(row.displayName) ?: BINARY_MIME_TYPE
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri(row.displayName, uri)
                addFlags(FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching { startActivity(Intent.createChooser(send, getString(R.string.download_share_action))) }
                .onFailure { toast(R.string.download_open_failure_no_handler) }
        }
    }

    private fun copyCompletedPath(row: DownloadTaskRow) {
        unavailableOutputIds -= row.taskId
        resolveCompletedOutput(row.taskId) { output ->
            val path = output?.displayPath
            if (path.isNullOrBlank()) return@resolveCompletedOutput toast(R.string.download_path_unavailable)
            getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText(getString(R.string.download_copy_path_action), path))
            toast(R.string.download_path_copied)
        }
    }

    /** 目录 ACTION_VIEW 不是 Android 强制协议，厂商文件管理器不支持时明确降级提示。 */
    private fun openCompletedLocation(row: DownloadTaskRow) {
        unavailableOutputIds -= row.taskId
        resolveCompletedOutput(row.taskId) { output ->
            val tree = output?.directoryUri?.let(Uri::parse)
            val directory = tree?.let { runCatching {
                DocumentsContract.buildDocumentUriUsingTree(it, DocumentsContract.getTreeDocumentId(it))
            }.getOrNull() }
            if (directory == null) return@resolveCompletedOutput toast(R.string.download_open_location_unsupported)
            val open = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(directory, DocumentsContract.Document.MIME_TYPE_DIR)
                clipData = ClipData.newRawUri(row.displayName, directory)
                addFlags(FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching { startActivity(open) }.onFailure {
                AppLogger.info("Download directory open failed: no compatible activity")
                toast(R.string.download_open_location_unsupported)
            }
        }
    }

    /** 单任务命令先核对 Provider 结果，取消失败时不能只刷新列表而让用户误以为已停止。 */
    private fun taskCall(method: String, taskId: String) {
        client.callAsync(method, Bundle().apply { putString(DownloadTaskContract.EXTRA_TASK_ID, taskId) }) { result ->
            if (result.getBoolean(DownloadTaskContract.RESULT_OK, false)) {
                when (method) {
                    DownloadTaskContract.METHOD_CANCEL -> showSnackbar(getString(R.string.download_cancelled))
                    DownloadTaskContract.METHOD_RETRY -> showSnackbar(getString(R.string.download_retry_started))
                    DownloadTaskContract.METHOD_DELETE_RECORD,
                    DownloadTaskContract.METHOD_DELETE_FILE_AND_RECORD -> showSnackbar(getString(R.string.download_task_deleted))
                }
            } else {
                val messageRes = DownloadFailureMessages.messageFor(
                    result.getString(DownloadTaskContract.RESULT_ERROR_CODE),
                    R.string.download_task_action_failed,
                )
                Toast.makeText(this, messageRes, Toast.LENGTH_SHORT).show()
            }
            refresh()
        }
    }

    /** 只有 URL 通过 HTTPS 校验后才生成路径文件名，不完整输入保持空白。 */
    private fun suggestedName(url: String): String? = runCatching {
        DownloadFileNamePolicy.suggest(null, DownloadUrlPolicy.requireFor(DownloadUse.IN_APP, url), null)
    }.getOrNull()

    /**
     * 页内提示条替代短 Toast：可附带一个就地动作，并在固定时长后自动收起。
     * 新提示直接覆盖旧提示，不排队，避免批量结束时连续弹出。
     */
    private fun showSnackbar(message: String, actionLabel: Int? = null, action: (() -> Unit)? = null) {
        snackbar.removeCallbacks(hideSnackbar)
        snackbarMessage.text = message
        if (actionLabel != null && action != null) {
            snackbarAction.setText(actionLabel)
            snackbarAction.visibility = View.VISIBLE
            snackbarAction.setOnClickListener {
                setSnackbarVisible(false)
                action()
            }
        } else {
            snackbarAction.visibility = View.GONE
            snackbarAction.setOnClickListener(null)
        }
        setSnackbarVisible(true)
        snackbar.postDelayed(hideSnackbar, if (action != null) SNACKBAR_ACTION_DURATION_MS else SNACKBAR_DURATION_MS)
    }

    /** 提示条显隐与列表底部留白同步：GONE 不会触发布局回调，因此收起时需主动恢复。 */
    private fun setSnackbarVisible(visible: Boolean) {
        snackbar.visibility = if (visible) View.VISIBLE else View.GONE
        updateListBottomPadding()
    }

    /** 提示条可见时列表底部让出“提示条高度 + 外边距”，保证最后一项可滚出遮挡；否则回到 XML 留白。 */
    private fun updateListBottomPadding() {
        val params = snackbar.layoutParams as? ViewGroup.MarginLayoutParams
        val reserved = if (snackbar.visibility == View.VISIBLE && snackbar.height > 0) {
            snackbar.height + (params?.topMargin ?: 0) + (params?.bottomMargin ?: 0)
        } else {
            0
        }
        val bottom = maxOf(listBasePaddingBottom, reserved)
        if (list.paddingBottom != bottom) {
            list.setPadding(list.paddingLeft, list.paddingTop, list.paddingRight, bottom)
        }
    }

    /** 任务创建成功：浏览器交接来源提供“返回网页”，并在首次创建后请求通知权限。 */
    private fun showCreatedFeedback(displayName: String) {
        val message = getString(R.string.download_started_format, displayName)
        if (launchedFromBrowser) showSnackbar(message, R.string.download_back_to_page) { finish() }
        else showSnackbar(message)
        // 只有浏览器交接的那一个任务提供返回入口，之后在本页新建的任务不再显示。
        launchedFromBrowser = false
        requestNotificationPermissionIfNeeded()
    }

    /** 页面可见期间结束的任务给出完成/失败提示，并附带“打开”或“重试”。 */
    private fun announceFinished(row: DownloadTaskRow) {
        if (row.status == "COMPLETED") {
            showSnackbar(getString(R.string.download_finished_format, row.displayName), R.string.download_open_action) {
                openCompletedOutput(row)
            }
        } else {
            val reason = getString(DownloadFailureMessages.reasonFor(row.failureCode) ?: R.string.download_reason_unknown)
            showSnackbar(getString(R.string.download_failed_format, row.displayName, reason), R.string.download_retry_action) {
                taskCall(DownloadTaskContract.METHOD_RETRY, row.taskId)
            }
        }
    }

    /** Android 13+ 完成通知需要运行时授权；只请求一次，拒绝后不再打扰。 */
    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val preferences = getSharedPreferences(PREFERENCES_NAME, MODE_PRIVATE)
        if (preferences.getBoolean(PREF_NOTIFICATION_ASKED, false)) return
        preferences.edit().putBoolean(PREF_NOTIFICATION_ASKED, true).apply()
        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    /** 剩余时间根据量级选择本地化格式，不将长时间直接显示为大数秒。 */
    private fun formatDuration(seconds: Long): String = when {
        seconds < 60 -> getString(R.string.download_duration_seconds, seconds)
        seconds < 3600 -> getString(R.string.download_duration_minutes_seconds, seconds / 60, seconds % 60)
        else -> getString(R.string.download_duration_hours_minutes, seconds / 3600, seconds % 3600 / 60)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun toast(stringId: Int) = Toast.makeText(this, stringId, Toast.LENGTH_SHORT).show()

    /** 仅在对话实际存在时抓取当前文本，不从剪贴板或其他全局状态隐式恢复。 */
    private fun currentCreateDialogDraft(): CreateDialogDraft? {
        val url = createUrlInput ?: return null
        val name = createNameInput ?: return null
        return CreateDialogDraft(url.text?.toString().orEmpty(), name.text?.toString().orEmpty())
    }

    private fun restorePendingCreate(state: Bundle): PendingCreate? {
        val url = state.getString(STATE_PENDING_URL)?.takeIf(String::isNotBlank) ?: return null
        val name = state.getString(STATE_PENDING_NAME)?.takeIf(String::isNotBlank) ?: return null
        return PendingCreate(url, name, authorizationViewModel.headersFor(url))
    }

    private fun restoreDialogDraft(state: Bundle): CreateDialogDraft? {
        if (!state.containsKey(STATE_CREATE_URL) && !state.containsKey(STATE_CREATE_NAME)) return null
        return CreateDialogDraft(
            url = state.getString(STATE_CREATE_URL).orEmpty(),
            displayName = state.getString(STATE_CREATE_NAME).orEmpty(),
        )
    }

    private data class PendingCreate(
        val url: String,
        val displayName: String,
        val requestHeaders: Map<String, String> = emptyMap(),
    )
    private sealed interface CreateOutcome {
        data object Created : CreateOutcome
        data object Cancelled : CreateOutcome
        data class Failed(val message: String) : CreateOutcome
    }
    private enum class FileConflictAction { OVERWRITE, RENAME }
    private data class CreateDialogDraft(val url: String = "", val displayName: String = "")
    /** 可授权 URI 只在 Activity 内存中短期存活，不进入 ViewModel 或 saved state。 */
    private data class ResolvedDownloadOutput(
        val fileUri: String,
        val directoryUri: String?,
        val displayPath: String,
        val mimeType: String?,
    ) {
        fun isApk(displayName: String): Boolean =
            mimeType.equals(APK_MIME_TYPE, ignoreCase = true) || displayName.endsWith(APK_EXTENSION, ignoreCase = true)
    }

    private data class TaskViewHolder(
        val icon: ImageView,
        val title: TextView,
        val status: TextView,
        val size: TextView,
        val percent: TextView,
        val detail: TextView,
        val action: ImageButton,
        val progress: SegmentedDownloadProgressView,
    )
    private enum class FolderRequestPurpose { CREATE_SUBMIT, CREATE_EDIT, SETTINGS }

    private val DownloadFilter.emptyText: Int
        get() = when (this) {
            DownloadFilter.ACTIVE -> R.string.download_empty_active
            DownloadFilter.COMPLETED -> R.string.download_empty_completed
            DownloadFilter.FAILED -> R.string.download_empty_failed
        }

    private val DownloadFilter.emptyHint: Int
        get() = when (this) {
            DownloadFilter.ACTIVE -> R.string.download_empty_active_hint
            DownloadFilter.COMPLETED -> R.string.download_empty_completed_hint
            DownloadFilter.FAILED -> R.string.download_empty_failed_hint
        }

    private val DownloadFilter.emptyIcon: Int
        get() = when (this) {
            DownloadFilter.ACTIVE -> R.drawable.ic_download
            DownloadFilter.COMPLETED -> R.drawable.ic_check
            DownloadFilter.FAILED -> R.drawable.ic_warning
        }

    private val DownloadFilter.label: Int
        get() = when (this) {
            DownloadFilter.ACTIVE -> R.string.download_filter_active
            DownloadFilter.COMPLETED -> R.string.download_filter_completed
            DownloadFilter.FAILED -> R.string.download_filter_failed
        }

    private enum class Action(val label: Int) {
        CANCEL(R.string.download_cancel_action), RETRY(R.string.download_retry_action),
        DELETE_RECORD(R.string.download_delete_record_action), DELETE_FILE(R.string.download_delete_file_action),
    }

    private enum class CompletedAction(val label: Int) {
        OPEN(R.string.download_open_action),
        SHARE(R.string.download_share_action),
        COPY_PATH(R.string.download_copy_path_action),
        OPEN_LOCATION(R.string.download_open_location_action),
        DELETE_RECORD(R.string.download_delete_record_action),
        DELETE_FILE(R.string.download_delete_file_action),
    }

    private enum class BatchAction(
        val label: Int,
        val description: Int,
        val icon: Int,
        val deletesFiles: Boolean = false,
    ) {
        CANCEL(R.string.download_batch_cancel, R.string.download_batch_cancel_description, R.drawable.ic_close),
        RETRY(R.string.download_batch_retry, R.string.download_batch_retry_description, R.drawable.ic_reload),
        REDOWNLOAD(R.string.download_batch_redownload, R.string.download_batch_redownload_description, R.drawable.ic_reload),
        DELETE_RECORD(
            R.string.download_batch_delete_records,
            R.string.download_batch_delete_records_description,
            R.drawable.ic_close,
        ),
        DELETE_FILE(
            R.string.download_batch_delete_files,
            R.string.download_batch_delete_files_description,
            R.drawable.ic_delete,
            deletesFiles = true,
        ),
    }

    companion object {
        const val EXTRA_PENDING_URL_TOKEN = "download_pending_url_token"
        // 通知点击时指定初始分类（DownloadFilter 名称），无效值回退到默认分类。
        const val EXTRA_INITIAL_FILTER = "download_initial_filter"
        private const val STATE_FROM_BROWSER = "download_from_browser"
        private const val PREFERENCES_NAME = "download_ui"
        private const val PREF_NOTIFICATION_ASKED = "notification_permission_asked"
        private const val SNACKBAR_DURATION_MS = 3_000L
        private const val SNACKBAR_ACTION_DURATION_MS = 6_000L
        private const val MAX_URL_LENGTH = 8_192
        private const val MAX_NAME_LENGTH = 120
        private const val MAX_DESTINATION_LABEL_LENGTH = 32
        private const val STATE_PENDING_DIRECTORY_URI = "download_pending_directory_uri"
        private const val STATE_FILTER = "download_filter"
        private const val STATE_INCOMING_URL = "download_create_incoming_url"
        private const val STATE_INCOMING_NAME = "download_create_incoming_name"
        private const val STATE_CREATE_DIALOG_VISIBLE = "download_create_dialog_visible"
        private const val STATE_CREATE_URL = "download_create_url"
        private const val STATE_CREATE_NAME = "download_create_name"
        private const val STATE_CREATE_ERROR = "download_create_error"
        private const val STATE_PENDING_URL = "download_create_pending_url"
        private const val STATE_PENDING_NAME = "download_create_pending_name"
        private const val STATE_FOLDER_PURPOSE = "download_create_folder_purpose"
        private const val STATE_PENDING_APK_TASK_ID = "download_pending_apk_task_id"
        private const val STATE_PENDING_APK_DISPLAY_NAME = "download_pending_apk_display_name"
        private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
        private const val APK_EXTENSION = ".apk"
        private const val BINARY_MIME_TYPE = "application/octet-stream"
    }
}
