package com.leapsea.aibrowser.ui

import android.content.Context
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseMessage
import com.leapsea.aibrowser.domain.autobrowse.ReloadReason

/** 自动浏览状态载荷的 Android 渲染器，只在界面层把稳定的状态码转换为文案。 */
fun Context.autoBrowseMessageText(message: AutoBrowseMessage): String = when (message) {
    AutoBrowseMessage.Idle -> getString(R.string.auto_browse_status_idle)
    is AutoBrowseMessage.OpeningList -> getString(R.string.auto_browse_status_opening_list, message.url)
    AutoBrowseMessage.WaitingForListReady -> getString(R.string.auto_browse_status_waiting_list_ready)
    AutoBrowseMessage.CheckingTopicAccess -> getString(R.string.auto_browse_status_checking_access)
    AutoBrowseMessage.UnsupportedPage -> getString(R.string.auto_browse_error_unsupported_page)
    AutoBrowseMessage.LeftAllowedHost -> getString(R.string.auto_browse_error_left_allowed_host)
    AutoBrowseMessage.LoginRequired -> getString(R.string.auto_browse_error_login_required)
    AutoBrowseMessage.BrowserClosed -> getString(R.string.auto_browse_status_browser_closed)
    is AutoBrowseMessage.ExtractionSummary -> getString(
        R.string.auto_browse_status_extraction_summary,
        message.candidateCount,
        message.prefilteredRestrictedCount,
        message.selectedCount,
    )
    AutoBrowseMessage.NoReadableTopics -> getString(R.string.auto_browse_status_no_readable_topics)
    AutoBrowseMessage.ExtractionFailed -> getString(R.string.auto_browse_error_extraction_failed)
    is AutoBrowseMessage.SkippedRestrictedTopic -> getString(
        R.string.auto_browse_status_skipped_restricted_topic,
        message.title,
    )
    is AutoBrowseMessage.ReadingTopic -> getString(
        R.string.auto_browse_status_reading_topic,
        message.title,
        message.seconds,
    )
    AutoBrowseMessage.TopicFinished -> getString(R.string.auto_browse_status_topic_finished)
    AutoBrowseMessage.CandidateListExhausted -> getString(R.string.auto_browse_status_candidate_list_exhausted)
    AutoBrowseMessage.ListReloadDue -> getString(R.string.auto_browse_status_list_reload_due)
    is AutoBrowseMessage.OpeningTopic -> getString(R.string.auto_browse_status_opening_topic, message.title)
    is AutoBrowseMessage.WaitingToReload -> getString(
        R.string.auto_browse_status_waiting_to_reload,
        autoBrowseReloadReasonText(message.reason),
        message.seconds,
    )
    AutoBrowseMessage.ReloadingList -> getString(R.string.auto_browse_status_reloading_list)
    AutoBrowseMessage.ConfigurationUnavailable -> getString(R.string.auto_browse_error_configuration_unavailable)
    AutoBrowseMessage.UserStopped -> getString(R.string.auto_browse_status_user_stopped)
    AutoBrowseMessage.StoppedFromNotification -> getString(R.string.auto_browse_status_stopped_from_notification)
    AutoBrowseMessage.TabClosed -> getString(R.string.auto_browse_status_tab_closed)
    AutoBrowseMessage.NetworkUnavailable -> getString(R.string.auto_browse_status_network_unavailable)
}

private fun Context.autoBrowseReloadReasonText(reason: ReloadReason): String = when (reason) {
    ReloadReason.NO_READABLE_TOPICS -> getString(R.string.auto_browse_reload_reason_no_readable_topics)
    ReloadReason.CANDIDATE_LIST_EXHAUSTED -> getString(R.string.auto_browse_reload_reason_candidate_list_exhausted)
    ReloadReason.LIST_RELOAD_DUE -> getString(R.string.auto_browse_reload_reason_list_reload_due)
}
