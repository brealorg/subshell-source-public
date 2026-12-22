package io.github.brealorg.subshell.ui.components

import io.github.brealorg.subshell.ui.UiText
import io.github.brealorg.subshell.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.IconButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.brealorg.subshell.data.account.RedditModeratorQueueItem
import io.github.brealorg.subshell.data.account.reportTarget
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import io.github.brealorg.subshell.data.account.ModeratorReportTarget
import io.github.brealorg.subshell.data.account.RedditModeratorAction
import io.github.brealorg.subshell.data.account.RedditModeratorActionPhase
import io.github.brealorg.subshell.data.account.RedditModeratorActionRequest
import io.github.brealorg.subshell.data.account.RedditModeratorActionUiState
import io.github.brealorg.subshell.data.account.RedditModeratorQueueKind
import io.github.brealorg.subshell.data.account.RedditRemovalReasonUiState
import io.github.brealorg.subshell.data.account.RedditRemovalStepOutcome
import io.github.brealorg.subshell.data.normalizeRedditCommunityName
import io.github.brealorg.subshell.ui.error.ErrorAction
import io.github.brealorg.subshell.ui.error.ErrorActionKind
import io.github.brealorg.subshell.ui.error.ErrorPresentation
import io.github.brealorg.subshell.ui.error.ErrorPresentationKind
import io.github.brealorg.subshell.ui.error.ViewportErrorHostState
import io.github.brealorg.subshell.ui.noticeFailure
import io.github.brealorg.subshell.ui.noticeInfo
import io.github.brealorg.subshell.ui.symbols.Symbols

/**
 * ISSUE295_MOD_ACTIONS_IN_THE_MENU_V1 (#295, reader request; owner: straight in
 * the ⋮ menu): a moderator approves, removes or marks as spam a post or comment
 * from wherever it is shown (feed, community, post, thread), not only from the
 * mod queue. The writes go through the queue's own owner-bound coordinator
 * (same authorization, same outcome-unknown handling); Remove opens the queue's
 * removal form (reason, mod note, removal message).
 *
 * ISSUE295_ONE_MODERATE_ENTRY_OPENS_A_SHEET_V1 (owner, after seeing a ⋮ menu
 * as tall as the screen; Material: a long list of actions on one object is a
 * bottom sheet, a menu stays short): the ⋮ menu has one "Moderate…" entry and
 * every moderator action for the item is in the sheet it opens.
 */
internal data class ModeratorQuickActionsEntryPoints(
    val canModerate: (String) -> Boolean,
    val moderate: (ModeratorReportTarget, RedditModeratorAction) -> Unit,
    // REMOVALFILL01: the author and post title fill the removal message's placeholders.
    val requestRemoval: (ModeratorReportTarget, ModeratorRemovalSubject) -> Unit,
    // REFINE03_THE_MODERATE_SHEET_BANS_OR_MUTES_THE_AUTHOR_V1: the item's author, for Ban and Mute;
    // REMOVALFILL01: the post's title, for the removal message.
    val openSheet: (ModeratorReportTarget, (() -> Unit)?, String?, String?) -> Unit = { _, _, _, _ -> },
)

internal val LocalModeratorQuickActions =
    staticCompositionLocalOf<ModeratorQuickActionsEntryPoints?> { null }

/** The removal form waiting to open and the menu action waiting for Reddit. */
@Stable
internal class ModeratorQuickActionsState {
    var sheetTarget by mutableStateOf<ModeratorReportTarget?>(null)

    /** ISSUE295_MODERATOR_SETS_POST_FLAIR_V1: how the open sheet's post changes its flair. */
    var sheetChangeFlair by mutableStateOf<(() -> Unit)?>(null)

    /** REFINE03_THE_MODERATE_SHEET_BANS_OR_MUTES_THE_AUTHOR_V1: the open sheet's author. */
    var sheetAuthor by mutableStateOf<String?>(null)

    /** REMOVALFILL01: the open sheet's post title. */
    var sheetPostTitle by mutableStateOf<String?>(null)
    var pendingRemoval by mutableStateOf<ModeratorReportTarget?>(null)
    var pendingRemovalSubject by mutableStateOf(ModeratorRemovalSubject())

    /** ISSUE295_SPAM_ASKS_FROM_THE_SHEET_TOO_V1: the spam question waiting for an answer. */
    var pendingSpam by mutableStateOf<RedditModeratorActionRequest?>(null)
    var awaiting by mutableStateOf<RedditModeratorActionRequest?>(null)
}

/** The request a menu action sends, or null when the target names no community. */
internal fun moderatorQuickActionRequest(
    accountStableId: String,
    target: ModeratorReportTarget,
    action: RedditModeratorAction,
): RedditModeratorActionRequest? {
    val community = target.communityName
        ?.let { name -> runCatching { normalizeRedditCommunityName(name) }.getOrNull() }
        ?: return null
    return runCatching {
        RedditModeratorActionRequest(
            accountStableId = accountStableId,
            communityName = community,
            thingFullname = target.fullname,
            action = action,
        )
    }.getOrNull()
}

/** One "Moderate…" entry in a post's or comment's ⋮ menu, for a moderator of its community. */
@Composable
internal fun ModeratorMenuItem(
    target: ModeratorReportTarget?,
    onDismissMenu: () -> Unit,
    onChangeFlair: (() -> Unit)? = null,
    author: String? = null,
    postTitle: String? = null,
) {
    val entries = LocalModeratorQuickActions.current ?: return
    val resolved = target ?: return
    val community = resolved.communityName ?: return
    if (!entries.canModerate(community)) return
    DropdownMenuItem(
        text = { Text(stringResource(R.string.comp_moderate)) },
        leadingIcon = { Icon(Symbols.AdminPanelSettings, contentDescription = null) },
        onClick = {
            onDismissMenu()
            entries.openSheet(resolved, onChangeFlair, author, postTitle)
        },
    )
}

/**
 * Every moderator action for one post or comment. Reports and Lock or
 * distinguish open the dialogs the ⋮ menu opened before
 * (MODERATION02A2_POST_REPORT_REOPEN_OUTSIDE_QUEUE_V1,
 * MODERATION02A2_COMMENT_REPORT_REOPEN_OUTSIDE_QUEUE_V1,
 * MODERATION02A3_POST_CONTENT_CONTROLS_REOPEN_V1,
 * MODERATION02A3_COMMENT_CONTENT_CONTROLS_REOPEN_V1).
 */
@Composable
internal fun ModeratorActionsSheet(
    target: ModeratorReportTarget,
    onModerate: (RedditModeratorAction) -> Unit,
    onRemove: () -> Unit,
    onOpenReports: () -> Unit,
    onOpenContentControls: () -> Unit,
    onDismiss: () -> Unit,
    onChangeFlair: (() -> Unit)? = null,
    author: String? = null,
    onBanAuthor: ((String) -> Unit)? = null,
    onMuteAuthor: ((String) -> Unit)? = null,
) {
    val isPost = target.fullname.startsWith("t3_")
    val authorName = moderatorSheetAuthor(author)
    ItemActionsSheet(
        title = (if (isPost) stringResource(R.string.all_moderate_post) else stringResource(R.string.all_moderate_comment)) +
            (target.communityName?.let { " · r/$it" } ?: ""),
        groups = listOf(
            listOf(
                SheetAction(stringResource(R.string.all_approve), Symbols.CheckCircle) { onModerate(RedditModeratorAction.APPROVE) },
                SheetAction(stringResource(R.string.all_remove), Symbols.Block) { onRemove() },
                SheetAction(stringResource(R.string.all_spam), Symbols.Report) { onModerate(RedditModeratorAction.SPAM) },
            ),
            listOfNotNull(
                // ISSUE295_MODERATOR_SETS_POST_FLAIR_V1: flair, NSFW and spoiler.
                onChangeFlair?.takeIf { isPost }?.let { change ->
                    SheetAction(stringResource(R.string.all_change_flair), Symbols.Label) { change() }
                },
                SheetAction(stringResource(R.string.all_lock_or_distinguish), Symbols.AdminPanelSettings) { onOpenContentControls() },
                SheetAction(stringResource(R.string.all_reports), Symbols.FactCheck) { onOpenReports() },
            ),
            // REFINE03_THE_MODERATE_SHEET_BANS_OR_MUTES_THE_AUTHOR_V1: the same editors as
            // User management, the name filled in; nothing is sent until the editor's own button.
            listOfNotNull(
                authorName?.let { name -> onBanAuthor?.let { ban ->
                    SheetAction(stringResource(R.string.mod_ban_author, "u/$name"), Symbols.Block) { ban(name) }
                } },
                authorName?.let { name -> onMuteAuthor?.let { mute ->
                    SheetAction(stringResource(R.string.mod_mute_author, "u/$name"), Symbols.VolumeOff) { mute(name) }
                } },
            ),
        ),
        onDismiss = onDismiss,
    )
}

/** A name the editors can take, or null for a deleted or missing author or the reader themselves. */
internal fun moderatorSheetAuthor(author: String?, readerName: String? = null): String? =
    author?.trim()?.removePrefix("u/")?.takeIf { name ->
        name.isNotEmpty() && !name.equals("[deleted]", ignoreCase = true) &&
            !name.equals(readerName?.trim()?.removePrefix("u/"), ignoreCase = true) &&
            runCatching { io.github.brealorg.subshell.data.account.normalizeRedditSafetyUsername(name) }.isSuccess
    }

private const val MODERATOR_ACTION_NOTICE_SCOPE = "moderator-action"

/**
 * REFINE04_A_REMOVAL_CAN_BE_UNDONE_V1 (owner, 2026-12-13; changes the 2026-10-10 choice of a plain
 * tray notice for moderator actions): a Remove or Spam from the menu offers Undo, which approves
 * the item again through the same write. Not when a removal message was sent (it cannot be taken
 * back), and never for Approve: Reddit has no "unapprove", and Remove is another state.
 */
internal fun moderatorUndoRequest(done: RedditModeratorActionRequest): RedditModeratorActionRequest? {
    if (done.action != RedditModeratorAction.REMOVE && done.action != RedditModeratorAction.SPAM) return null
    if (done.removalMessage != null) return null
    return RedditModeratorActionRequest(
        accountStableId = done.accountStableId,
        communityName = done.communityName,
        thingFullname = done.thingFullname,
        action = RedditModeratorAction.APPROVE,
    )
}

internal fun moderatorQuickActionSuccessTitle(request: RedditModeratorActionRequest): UiText {
    // TRANSLATE14: one whole title per action and kind.
    val post = request.thingFullname.startsWith("t3_")
    return UiText.Resource(
        when (request.action) {
            RedditModeratorAction.APPROVE -> if (post) R.string.comp_quick_post_approved else R.string.comp_quick_comment_approved
            RedditModeratorAction.REMOVE -> if (post) R.string.comp_quick_post_removed else R.string.comp_quick_comment_removed
            RedditModeratorAction.SPAM -> if (post) R.string.comp_quick_post_spam else R.string.comp_quick_comment_spam
            else -> R.string.comp_quick_done
        },
    )
}

/**
 * The removal form for a menu Remove, the authorization question when Reddit
 * needs it, and one tray notice when Reddit answered a menu action. A queue or
 * report action (another request) is left to its own surface.
 */
@Composable
internal fun ModeratorQuickActionsHost(
    quickActions: ModeratorQuickActionsState,
    accountStableId: String,
    actionState: RedditModeratorActionUiState,
    // REFINE03: the reader is never offered a ban or mute of themselves.
    readerName: String? = null,
    removalReasonState: RedditRemovalReasonUiState,
    onLoadRemovalReasons: (String, String, Boolean) -> Unit,
    onAuthorizeRemovalReasons: () -> Unit,
    onModerate: (RedditModeratorActionRequest) -> Unit,
    onAuthorize: () -> Unit,
    savedResponses: SavedResponseActions,
    notices: ViewportErrorHostState?,
    onRetry: () -> Unit = {},
    // ISSUE295_REMOVED_POST_IS_MARKED_V1: runs once Reddit confirmed the action.
    onApplied: (RedditModeratorActionRequest) -> Unit = {},
) {
    quickActions.sheetTarget?.let { target ->
        val reports = LocalModeratorReports.current
        val contentControls = LocalModeratorContentControls.current
        val userManagement = LocalModeratorUserManagement.current
        val community = target.communityName
        val closeSheet = {
            quickActions.sheetTarget = null
            quickActions.sheetChangeFlair = null
            quickActions.sheetAuthor = null
            quickActions.sheetPostTitle = null
        }
        val manageUsers = community?.takeIf(userManagement.canInspect)
        // REMOVALFILL01: read while the sheet is open; it closes before its action runs.
        val removalSubject = ModeratorRemovalSubject(
            author = quickActions.sheetAuthor,
            postTitle = quickActions.sheetPostTitle,
        )
        ModeratorActionsSheet(
            target = target,
            onModerate = { action ->
                moderatorQuickActionRequest(accountStableId, target, action)?.let { request ->
                    if (action == RedditModeratorAction.SPAM) {
                        quickActions.pendingSpam = request
                    } else {
                        quickActions.awaiting = request
                        onModerate(request)
                    }
                }
            },
            onRemove = {
                quickActions.pendingRemovalSubject = removalSubject
                quickActions.pendingRemoval = target
            },
            onOpenReports = { reports?.open?.invoke(target) },
            onOpenContentControls = { contentControls?.open?.invoke(target) },
            onDismiss = closeSheet,
            onChangeFlair = quickActions.sheetChangeFlair,
            author = moderatorSheetAuthor(quickActions.sheetAuthor, readerName),
            onBanAuthor = manageUsers?.let { name ->
                { author: String ->
                    closeSheet()
                    userManagement.openEditor(name, author, ModeratorUserEditorKind.BAN, removalPlaceholderValues(target, removalSubject))
                }
            },
            onMuteAuthor = manageUsers?.let { name ->
                { author: String ->
                    closeSheet()
                    userManagement.openEditor(name, author, ModeratorUserEditorKind.MUTE, null)
                }
            },
        )
    }
    // A question asked for one account never stays open for another
    // (MODERATION02A1: no confirmation is kept across an account change).
    LaunchedEffect(accountStableId) {
        if (quickActions.pendingSpam?.accountStableId != accountStableId) quickActions.pendingSpam = null
    }
    quickActions.pendingSpam?.let { spam ->
        ModeratorSpamConfirmationDialog(
            kind = if (spam.thingFullname.startsWith("t3_")) {
                RedditModeratorQueueKind.POST
            } else {
                RedditModeratorQueueKind.COMMENT
            },
            confirmation = spam,
            summary = null,
            canConfirm = spam.accountStableId == accountStableId && !actionState.inProgress,
            onConfirm = {
                quickActions.pendingSpam = null
                if (spam.accountStableId == accountStableId) {
                    quickActions.awaiting = spam
                    onModerate(spam)
                }
            },
            onDismiss = { quickActions.pendingSpam = null },
        )
    }
    quickActions.pendingRemoval?.let { target ->
        val request = moderatorQuickActionRequest(accountStableId, target, RedditModeratorAction.REMOVE)
        if (request == null) {
            quickActions.pendingRemoval = null
        } else {
            ModeratorRemovalDialog(
                thingFullname = target.fullname,
                kind = if (target.fullname.startsWith("t3_")) {
                    RedditModeratorQueueKind.POST
                } else {
                    RedditModeratorQueueKind.COMMENT
                },
                accountStableId = accountStableId,
                communityName = request.communityName,
                displayCommunityName = request.communityName,
                actionUiState = actionState,
                removalReasonState = removalReasonState,
                removalReasonsCommunity = request.communityName,
                onLoadRemovalReasons = { force ->
                    onLoadRemovalReasons(accountStableId, request.communityName, force)
                },
                onAuthorizeRemovalReasons = onAuthorizeRemovalReasons,
                onModerate = { removal ->
                    quickActions.awaiting = removal
                    onModerate(removal)
                },
                onDismiss = { quickActions.pendingRemoval = null },
                savedResponses = savedResponses,
                placeholders = removalPlaceholderValues(target, quickActions.pendingRemovalSubject),
            )
        }
    }

    val currentAccount = rememberUpdatedState(accountStableId)
    val currentOnModerate = rememberUpdatedState(onModerate)
    val awaiting = quickActions.awaiting
    val answered = actionState.request
    val ours = awaiting != null && answered != null &&
        answered.thingFullname == awaiting.thingFullname &&
        answered.action == awaiting.action &&
        answered.communityName == awaiting.communityName &&
        answered.accountStableId == awaiting.accountStableId
    LaunchedEffect(ours, actionState.phase, actionState.completionRevision) {
        if (!ours) return@LaunchedEffect
        when (actionState.phase) {
            RedditModeratorActionPhase.SUCCEEDED -> {
                quickActions.awaiting = null
                onApplied(awaiting)
                val partial = actionState.removalReasonWarning ||
                    actionState.removalMessageOutcome == RedditRemovalStepOutcome.FAILED
                if (partial) {
                    notices.noticeFailure(
                        moderatorQuickActionSuccessTitle(awaiting),
                        removalPartialSuccessMessage(
                            actionState.removalReasonWarning,
                            actionState.removalMessageOutcome,
                        ),
                    )
                } else {
                    val undo = moderatorUndoRequest(awaiting)
                    if (undo == null) {
                        notices.noticeInfo(
                            moderatorQuickActionSuccessTitle(awaiting),
                            UiText.Plain("r/${awaiting.communityName}"),
                        )
                    } else {
                        notices.noticeInfo(
                            moderatorQuickActionSuccessTitle(awaiting),
                            UiText.Plain("r/${awaiting.communityName}"),
                            UiText.Resource(R.string.comp_undo),
                        ) {
                            // Only on the account that removed it (a notice can outlive a switch).
                            if (currentAccount.value == undo.accountStableId && quickActions.awaiting == null) {
                                quickActions.awaiting = undo
                                currentOnModerate.value(undo)
                            }
                        }
                    }
                }
            }
            RedditModeratorActionPhase.FAILED -> {
                // ISSUE295_QUEUE_USES_THE_SHEET_V1: the queue's inline Retry moved
                // here, so a failure that can be sent again offers it in the tray.
                val retryable = actionState.retryable
                if (!retryable) quickActions.awaiting = null
                notices?.present(
                    scopeKey = MODERATOR_ACTION_NOTICE_SCOPE,
                    presentation = ErrorPresentation(
                        kind = ErrorPresentationKind.DEGRADED,
                        title = UiText.Resource(R.string.ep_moderator_action_failed),
                        message = moderatorActionFailureMessage(actionState),
                        primaryAction = ErrorAction(ErrorActionKind.RETRY, UiText.Resource(R.string.ep_retry)).takeIf { retryable },
                    ),
                    failureDetails = actionState.failureDetails,
                    onRetry = if (retryable) onRetry else null,
                )
            }
            else -> Unit
        }
    }
    if (ours && actionState.phase == RedditModeratorActionPhase.AUTHORIZATION_REQUIRED) {
        AlertDialog(
            onDismissRequest = { quickActions.awaiting = null },
            title = { Text(stringResource(R.string.comp_allow_moderation)) },
            text = {
                Text(
                    stringResource(R.string.all2_reddit_needs_you_to_allow_subshell_to),
                )
            },
            confirmButton = {
                TextButton(onClick = onAuthorize) { Text(stringResource(R.string.comp_allow)) }
            },
            dismissButton = {
                TextButton(onClick = { quickActions.awaiting = null }) { Text(stringResource(R.string.comp_cancel)) }
            },
        )
    }
}

/**
 * ISSUE295_QUEUE_USES_THE_SHEET_V1 (owner: one moderator design): a queue card
 * keeps the two actions a moderator triages with, Approve and Remove, and ⋮
 * opens the same Moderate sheet as a post's menu (Spam, Lock or distinguish,
 * Reports). The writes go through the same entry points, so the answer is the
 * same tray notice and the same authorization question.
 */
@Composable
internal fun ModeratorQueueItemActions(
    item: RedditModeratorQueueItem,
    inProgress: Boolean,
    // REFINE05_THE_QUEUE_SHEET_CHANGES_A_POSTS_FLAIR_V1: as the sheet from a post's menu; null where
    // the card cannot open its post (Mod tools' list).
    onChangeFlair: (() -> Unit)? = null,
) {
    val entries = LocalModeratorQuickActions.current ?: return
    val target = item.reportTarget()
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(
            modifier = Modifier.heightIn(min = 48.dp),
            onClick = { entries.moderate(target, RedditModeratorAction.APPROVE) },
            enabled = !inProgress,
        ) {
            ModeratorActionIcon(Symbols.Check)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.comp_approve))
        }
        TextButton(
            modifier = Modifier.heightIn(min = 48.dp),
            onClick = { entries.requestRemoval(target, item.removalSubject()) },
            enabled = !inProgress,
        ) {
            ModeratorActionIcon(Symbols.Block)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.comp_remove))
        }
        Spacer(Modifier.weight(1f))
        IconButton(onClick = { entries.openSheet(target, onChangeFlair.takeIf { item.kind == RedditModeratorQueueKind.POST }, item.author, item.removalSubject().postTitle) }) {
            Icon(Symbols.MoreVert, contentDescription = stringResource(R.string.comp_more_moderator_actions))
        }
    }
}

/** ISSUE295_REMOVED_POST_IS_MARKED_V1: a removed post is marked for a moderator of its community. */
internal fun postShowsRemoved(post: io.github.brealorg.subshell.model.Post, entries: ModeratorQuickActionsEntryPoints?): Boolean =
    post.removed && entries?.canModerate?.invoke(post.community) == true

/** REMOVALFILL01: a queue item's author and the title of its post. */
internal fun RedditModeratorQueueItem.removalSubject(): ModeratorRemovalSubject = ModeratorRemovalSubject(
    author = author,
    postTitle = when (kind) {
        RedditModeratorQueueKind.POST -> details.post?.title ?: summary
        RedditModeratorQueueKind.COMMENT -> details.linkTitle ?: details.post?.title
    },
)
