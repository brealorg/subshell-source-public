package io.github.brealorg.subshell.ui.app

import io.github.brealorg.subshell.R
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import io.github.brealorg.subshell.ui.AuthenticatedMainFeedLandingDecision
import io.github.brealorg.subshell.ui.FeedSource
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.authenticatedMainFeedLandingRouteEligible
import io.github.brealorg.subshell.ui.resolveAuthenticatedLandingFeed
import io.github.brealorg.subshell.ui.uiDebugLog

/**
 * The effects SubshellApp runs when the active account changes: the
 * account-scoped moderator directory refresh (MOD01A1) and the one-shot authenticated main-feed landing after a connect
 * (AUTH07B2: wait for authoritative subscriptions, then Home or Popular;
 * abort on an account change or a manual choice, defer on a context route).
 *
 * Moved out of SubshellApp verbatim, in their original order.
 */
@Composable
internal fun AccountScopedEffects(
    state: SubshellState,
    moderatorTools: ModeratorToolsEntryPoints,
    redditFeed: FeedEntryPoints,
    activeCustomFeedPath: String?,
    pendingAuthenticatedLandingAccountIdState: MutableState<String?>,
    // ISSUE257_COLD_START_LANDS_ON_CACHED_SUBSCRIPTIONS_V1: the account the app
    // was composed with (null once another account became active).
    coldStartAccountId: String? = null,
    redditModeration: ModerationQueueEntryPoints = ModerationQueueEntryPoints(),
    redditModmail: ModmailEntryPoints = ModmailEntryPoints(),
) {
    val onLoadRedditModeratorCommunities = moderatorTools.onLoadRedditModeratorCommunities
    val redditSubscriptionsState = redditFeed.redditSubscriptionsState
    var pendingAuthenticatedLandingAccountId by pendingAuthenticatedLandingAccountIdState
    // MOD01A1_ACCOUNT_SCOPED_MODERATOR_DIRECTORY_REFRESH_V1
    LaunchedEffect(
        state.activeAccountId,
        state.activeAccountIsAuthenticated,
    ) {
        if (state.activeAccountIsAuthenticated) {
            onLoadRedditModeratorCommunities(state.activeAccountId, false)
        }
    }
    // MODDIRECTORY01_A_FAILED_READ_IS_RETRIED_ON_RETURN_V1: one failed read of
    // the moderator directory hid the Mod tab and Mod tools for the whole
    // process (an empty directory shows no failure either). Coming back to the
    // app asks again; the coordinator does nothing while the directory is
    // loading or loaded, so this costs nothing once it has been read.
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        if (state.activeAccountIsAuthenticated) {
            onLoadRedditModeratorCommunities(state.activeAccountId, false)
        }
    }
    // INBOXSWIPE01_THE_COUNTS_ARE_READ_BEFORE_THE_MOD_TAB_OPENS_V1 (owner 2026-12-16): the queue
    // and Modmail were read only when their tab opened, so the Inbox, Mod, Queue and Modmail
    // badges said nothing until then (22 and 14 appeared on the tap). Once the account is known to
    // moderate, both are read as the tab would read them (nothing happens when already read), on a
    // main screen only: a community's own queue shares the moderation state and is never replaced.
    // Coming back after MOD_COUNTS_REFRESH_AFTER_MILLIS reads Modmail's counts alone (an open
    // conversation and the list stay) and, outside the Inbox, the queue again.
    val moderationState = redditModeration.redditModerationState
    val accountModerates = state.activeAccountIsAuthenticated &&
        moderationState.matchesAccount(state.activeAccountId) &&
        moderationState.directoryLoaded &&
        moderationState.moderatedCommunities.isNotEmpty()
    // REVIEW114_A_RECREATION_IS_NOT_A_RETURN_V1 (review of everything since 1.0.14): the time was a
    // plain remember, so a rotation or a theme change started again at 0 and the ON_RESUME the new
    // observer is handed at once sent a forced queue reload and a Modmail count read every time.
    // It survives the recreation, and starts at the composing moment: the first ON_RESUME is the
    // one the observer is handed, not a return (the LaunchedEffect below reads the counts then).
    val modCountsReadAt = androidx.compose.runtime.saveable.rememberSaveable(state.activeAccountId) {
        androidx.compose.runtime.mutableLongStateOf(System.currentTimeMillis())
    }
    LaunchedEffect(state.activeAccountId, accountModerates) {
        if (accountModerates && state.currentNavigationRoute is io.github.brealorg.subshell.ui.SubshellRoute.Main) {
            modCountsReadAt.longValue = System.currentTimeMillis()
            redditModeration.onLoadRedditModQueue(
                state.activeAccountId,
                io.github.brealorg.subshell.data.account.REDDIT_MODERATION_AGGREGATE_QUEUE,
                false,
            )
            redditModmail.onLoadRedditModmail(state.activeAccountId, false)
        }
    }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        val now = System.currentTimeMillis()
        if (!accountModerates || now - modCountsReadAt.longValue < MOD_COUNTS_REFRESH_AFTER_MILLIS) return@LifecycleEventEffect
        modCountsReadAt.longValue = now
        redditModmail.onRefreshRedditModmailUnreadCounts(state.activeAccountId)
        val route = state.currentNavigationRoute
        if (route is io.github.brealorg.subshell.ui.SubshellRoute.Main &&
            route.destination != io.github.brealorg.subshell.ui.MainDestination.INBOX
        ) {
            redditModeration.onLoadRedditModQueue(
                state.activeAccountId,
                io.github.brealorg.subshell.data.account.REDDIT_MODERATION_AGGREGATE_QUEUE,
                true,
            )
        }
    }
    // LOWUI8_ACCOUNT_RESETS_ONLY_ON_A_CHANGE_V1 (OCB-109): the inbox tab is
    // reset by its rememberSaveable(state.activeAccountId) owner in
    // SubshellApp; an effect here also ran on every recreation and threw
    // the restored tab away.

    LaunchedEffect(
        pendingAuthenticatedLandingAccountId,
        state.activeAccountId,
        state.activeAccountIsAuthenticated,
        state.destination,
        state.currentNavigationRoute,
        activeCustomFeedPath,
        redditSubscriptionsState.accountStableId,
        redditSubscriptionsState.loading,
        redditSubscriptionsState.loaded,
        redditSubscriptionsState.fromCache,
        redditSubscriptionsState.failureKind,
        redditSubscriptionsState.contentRevision,
        redditSubscriptionsState.communities.size,
    ) {
        val pendingAccountId =
            pendingAuthenticatedLandingAccountId
                ?: return@LaunchedEffect

        if (
            !state.activeAccountIsAuthenticated ||
            pendingAccountId != state.activeAccountId
        ) {
            pendingAuthenticatedLandingAccountId = null
            return@LaunchedEffect
        }

        if (
            !authenticatedMainFeedLandingRouteEligible(
                currentRoute = state.currentNavigationRoute,
                activeCustomFeedPath = activeCustomFeedPath,
            )
        ) {
            uiDebugLog(
                "SubshellAuthLanding",
                "phase=context_route_deferred",
            )
            return@LaunchedEffect
        }

        when (
            resolveAuthenticatedLandingFeed(
                accountStableId = pendingAccountId,
                subscriptions = redditSubscriptionsState,
                coldStart = pendingAccountId == coldStartAccountId,
                startFeed = state.startFeed,
            )
        ) {
            AuthenticatedMainFeedLandingDecision.WAIT -> Unit
            AuthenticatedMainFeedLandingDecision.ABORT -> {
                pendingAuthenticatedLandingAccountId = null
            }
            AuthenticatedMainFeedLandingDecision.HOME -> {
                pendingAuthenticatedLandingAccountId = null
                state.applyAuthenticatedMainFeedLanding(
                    FeedSource.HOME,
                )
            }
            AuthenticatedMainFeedLandingDecision.POPULAR -> {
                pendingAuthenticatedLandingAccountId = null
                state.applyAuthenticatedMainFeedLanding(
                    FeedSource.POPULAR,
                )
            }
            AuthenticatedMainFeedLandingDecision.ALL -> {
                pendingAuthenticatedLandingAccountId = null
                state.applyAuthenticatedMainFeedLanding(
                    FeedSource.ALL,
                )
            }
        }
    }
}

/** INBOXSWIPE01: how old the queue and Modmail counts may be when the reader comes back. */
internal const val MOD_COUNTS_REFRESH_AFTER_MILLIS = 15L * 60L * 1000L
