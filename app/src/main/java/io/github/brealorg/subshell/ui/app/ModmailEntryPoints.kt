package io.github.brealorg.subshell.ui.app

import io.github.brealorg.subshell.data.account.RedditModmailListMode
import io.github.brealorg.subshell.data.account.RedditModmailTriageAction
import io.github.brealorg.subshell.data.account.RedditModmailUiState
import io.github.brealorg.subshell.inbox.ModmailNotificationTarget

/**
 * The modmail runtime as SubshellApp receives it from MainActivity: the UI
 * state, the ViewModel entry points and the notification hand-off. Property
 * names and defaults are the former SubshellApp parameters, unchanged.
 */
data class ModmailEntryPoints(
    val redditModmailState: RedditModmailUiState = RedditModmailUiState(),
    val onLoadRedditModmail: (String, Boolean) -> Unit = { _, _ -> },
    val onAppendRedditModmail: (String) -> Unit = {},
    val onSelectRedditModmailListMode: (String, RedditModmailListMode) -> Unit = { _, _ -> },
    val onOpenRedditModmailConversation: (String, String) -> Unit = { _, _ -> },
    val onSendRedditModmailMessage: (String, String, String, Boolean, Boolean) -> Unit =
        { _, _, _, _, _ -> },
    val onSetRedditModmailArchived: (String, String, Boolean) -> Unit = { _, _, _ -> },
    val onSetRedditModmailUnread: (String, String, Boolean) -> Unit = { _, _, _ -> },
    // INBOXSWIPE01: from the list, without opening the conversation.
    val onRefreshRedditModmailUnreadCounts: (String) -> Unit = {},
    val onSetRedditModmailReadFromList: (String, List<String>, Boolean) -> Unit = { _, _, _ -> },
    val onSetRedditModmailArchivedFromList: (String, String, Boolean) -> Unit = { _, _, _ -> },
    val onVerifyRedditModmailReadState: (String, String) -> Unit = { _, _ -> },
    val onApplyRedditModmailTriage: (String, String, RedditModmailTriageAction) -> Unit =
        { _, _, _ -> },
    val onCloseRedditModmailConversation: () -> Unit = {},
    val onAuthorizeRedditModmail: (String) -> Unit = {},
    val modmailNotificationTarget: ModmailNotificationTarget? = null,
    val onModmailNotificationConsumed: () -> Unit = {},
)
