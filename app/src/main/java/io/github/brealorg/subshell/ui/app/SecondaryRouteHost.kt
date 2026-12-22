package io.github.brealorg.subshell.ui.app

import io.github.brealorg.subshell.data.account.CommentTargetLookup
import io.github.brealorg.subshell.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import io.github.brealorg.subshell.ui.useExpandedSettingsListDetail
import androidx.compose.ui.Modifier
import io.github.brealorg.subshell.backup.SettingsBackupRepository
import io.github.brealorg.subshell.data.RedditAccountHistoryKind
import io.github.brealorg.subshell.data.RedditProfilePostsOrder
import io.github.brealorg.subshell.data.account.AccountSessionDirectory
import io.github.brealorg.subshell.data.account.CommunityMembershipAction
import io.github.brealorg.subshell.data.account.CommunityMembershipUiState
import io.github.brealorg.subshell.data.account.ConnectAccountUiState
import io.github.brealorg.subshell.data.account.RedditAccountHistoryUiState
import io.github.brealorg.subshell.data.account.RedditCommunityDiscoveryUiState
import io.github.brealorg.subshell.data.account.RedditSavedHistoryUiState
import io.github.brealorg.subshell.data.account.RedditSubscriptionsUiState
import io.github.brealorg.subshell.model.CommunityDiscoverySort
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.offline.OfflineSourceKind
import io.github.brealorg.subshell.ui.ExpandedContextDiscoveryMaxWidth
import io.github.brealorg.subshell.ui.ExpandedContextReadingMaxWidth
import io.github.brealorg.subshell.ui.ExpandedContextUtilityMaxWidth
import io.github.brealorg.subshell.ui.FeedSource
import io.github.brealorg.subshell.ui.RedditLinkHandlingState
import io.github.brealorg.subshell.ui.SecondaryDestination
import io.github.brealorg.subshell.ui.SubshellRoute
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.app.ExpandedContextSurface
import io.github.brealorg.subshell.ui.screens.ExploreCommunitiesScreen
import io.github.brealorg.subshell.ui.screens.HelpScreen
import io.github.brealorg.subshell.ui.screens.OfflineReadingRuntime
import io.github.brealorg.subshell.ui.screens.SettingsDestination
import io.github.brealorg.subshell.ui.screens.settingsDestinationParent
import io.github.brealorg.subshell.ui.screens.SettingsPaneRole
import io.github.brealorg.subshell.ui.screens.SettingsScreen
import io.github.brealorg.subshell.ui.screens.settingsRootDestinations

/**
 * The Secondary route branch of SubshellApp's route dispatch: Settings,
 * Library, Help and Explore, each on a width-bounded context surface.
 * Moved verbatim; the SubshellApp vars it writes arrive as MutableState.
 */
@Composable
internal fun SecondaryRouteHost(
    accountConnect: AccountConnectEntryPoints,
    customFeeds: CustomFeedsEntryPoints,
    redditAccountHistoryState: RedditAccountHistoryUiState,
    onRefreshRedditAccountHistory: (String, String, RedditAccountHistoryKind, RedditProfilePostsOrder) -> Unit,
    onAppendRedditAccountHistory: (String, String, RedditAccountHistoryKind, RedditProfilePostsOrder) -> Unit,
    redditSavedHistoryState: RedditSavedHistoryUiState,
    onRefreshRedditSavedHistory: (String, String) -> Unit,
    onAppendRedditSavedHistory: (String, String) -> Unit,
    onResolveRedditSavedCommentTarget: (String, String, String, (CommentTargetLookup) -> Unit) -> Unit,
    onAuthorizeRedditProfileHistory: (String, String) -> Unit,
    redditFeed: FeedEntryPoints,
    redditCommunity: CommunityEntryPoints,
    onRedditConfigurationChanged: () -> Unit,
    redditLinkHandlingState: RedditLinkHandlingState,
    onOpenRedditLinkSettings: () -> Unit,
    state: SubshellState,
    backupRepository: SettingsBackupRepository,
    route: SubshellRoute.Secondary,
    padding: PaddingValues,
    expandedWindowLayout: Boolean,
    screenStateHolder: SaveableStateHolder,
    pendingAuthenticatedLandingAccountIdState: MutableState<String?>,
    activeCustomFeedPathState: MutableState<String?>,
    requestedSettingsDestinationNameState: MutableState<String>,
) {
    var pendingAuthenticatedLandingAccountId by pendingAuthenticatedLandingAccountIdState
    var activeCustomFeedPath by activeCustomFeedPathState
    var requestedSettingsDestinationName by requestedSettingsDestinationNameState
    val communityMembershipState = redditCommunity.communityMembershipState
    val onChangeCommunityMembership = redditCommunity.onChangeCommunityMembership
    val redditCommunityDiscoveryState = redditCommunity.redditCommunityDiscoveryState
    val onLoadRedditCommunityDiscovery = redditCommunity.onLoadRedditCommunityDiscovery
    val redditSubscriptionsState = redditFeed.redditSubscriptionsState
    val onLoadRedditSubscriptions = redditFeed.onLoadRedditSubscriptions
    val accountSessionDirectory = accountConnect.accountSessionDirectory
    val onLogoutActiveAccount = accountConnect.onLogoutActiveAccount
    val onReconnectAccount = accountConnect.onReconnectAccount
    val onlineVisibilityRuntime = accountConnect.onlineVisibilityRuntime
    val connectAccountState = accountConnect.connectAccountState
    val onConnectAccount = accountConnect.onConnectAccount
    val onCancelConnectAccount = accountConnect.onCancelConnectAccount
    val onResetConnectAccount = accountConnect.onResetConnectAccount
    when (route.secondaryDestination) {
        SecondaryDestination.NEW_MESSAGE -> Unit
        SecondaryDestination.SETTINGS -> {
            // READINGPAGE01_SETTINGS_KEEPS_ITS_PAGE_UNDER_ANOTHER_V1: the page and the place on it stay
            // while a community or feed is open above Settings; a new visit starts on the list.
            remember { state.takeSettingsOpenedAnew().also { anew -> if (anew) screenStateHolder.removeState(SETTINGS_STATE_KEY) } }
            screenStateHolder.SaveableStateProvider(SETTINGS_STATE_KEY) {
                // TABLETAUDIT01_A_FOLD_KEEPS_THE_SETTINGS_AREA_V1 (code review 2026-11-29): the page
                // the reader is on, kept above the one- and two-pane branches, so a fold or unfold
                // opens the other layout on the same page instead of the list or the first area.
                var openSettingsPage by rememberSaveable { mutableStateOf(SettingsDestination.ROOT.name) }
                // The page the one-pane screen starts on: the open page when that branch is entered.
                var singleSettingsStart = SettingsDestination.ROOT.name
                val settingsScreen: @Composable (
                    Modifier,
                    SettingsPaneRole,
                    String?,
                    ((String) -> Unit)?,
                ) -> Unit = { settingsModifier, paneRole, selectedDestination, onOpenDestination ->
                    SettingsScreen(
                        modifier = settingsModifier,
                        state = state,
                        backupRepository = backupRepository,
                        onBack = state::closeSecondary,
                        accountSettingsRuntime =
                            io.github.brealorg.subshell.ui.components.AccountSettingsRuntime(
                                connectAccountState = connectAccountState,
                                onlineVisibility = onlineVisibilityRuntime,
                                onConnectAccount = onConnectAccount,
                                onCancelConnectAccount = onCancelConnectAccount,
                                onResetConnectAccount = onResetConnectAccount,
                                onReconnectAccount = onReconnectAccount,
                                checkRedditAccess = accountConnect.checkRedditAccess,
                                onLogoutActiveAccount = { onComplete ->
                                    onLogoutActiveAccount { cleared ->
                                        if (cleared) {
                                            pendingAuthenticatedLandingAccountId = null
                                            activeCustomFeedPath = null
                                            val synchronized = runCatching {
                                                accountSessionDirectory?.snapshot()
                                            }.getOrNull()?.also(
                                                state::synchronizeAccountSessions,
                                            )
                                            // SECHARDEN03_A_LOGGED_OUT_ACCOUNTS_DRAFTS_GO_WITH_IT_V1
                                            if (synchronized != null) state.forgetDraftsOfAccountsNoLongerListed()
                                        }
                                        onComplete(cleared)
                                    }
                                },
                            ),
                        initialDestinationName =
                            when (paneRole) {
                                SettingsPaneRole.SINGLE -> requestedSettingsDestinationName
                                SettingsPaneRole.LIST -> SettingsDestination.ROOT.name
                                SettingsPaneRole.DETAIL -> selectedDestination ?: SettingsDestination.ROOT.name
                            },
                        onInitialDestinationConsumed = {
                            requestedSettingsDestinationName =
                                SettingsDestination.ROOT.name
                        },
                        onRedditConfigurationChanged =
                            onRedditConfigurationChanged,
                        redditLinkHandlingState =
                            redditLinkHandlingState,
                        onOpenRedditLinkSettings =
                            onOpenRedditLinkSettings,
                        offlineReadingRuntime = OfflineReadingRuntime(
                            customFeedsState = customFeeds.customFeedsState,
                            onLoadCustomFeeds = customFeeds.onLoadCustomFeeds,
                            onOpenSource = { source ->
                                when (source.kind) {
                                    OfflineSourceKind.MAIN_FEED -> {
                                        activeCustomFeedPath = null
                                        state.selectFeedSource(FeedSource.valueOf(source.id), mainFeedShown = false)
                                    }
                                    OfflineSourceKind.COMMUNITY -> state.openSubreddit(source.id)
                                    OfflineSourceKind.CUSTOM_FEED -> state.openCustomFeed(source.id)
                                }
                            },
                        ),
                        paneRole = paneRole,
                        selectedDestinationName = selectedDestination,
                        onOpenDestination = onOpenDestination,
                        restoredDestinationName = singleSettingsStart
                            .takeIf { paneRole == SettingsPaneRole.SINGLE && it != SettingsDestination.ROOT.name },
                        onDestinationShown = { page ->
                            if (paneRole != SettingsPaneRole.LIST) openSettingsPage = page
                        },
                    )
                }
                // SETTINGSPAGESTATE01_A_LAYOUT_CHANGE_KEEPS_THE_PAGES_CHOICES_V1 (owner 2026-12-21): the
                // page screen moves between the one-pane branch and the detail pane, so what the reader
                // chose on the page (Usage's period, an open dialog, the place in the list) stays when a
                // rotation or fold changes the layout. The app handles those changes itself, so the
                // branch switches live and rememberSaveable alone started the page afresh.
                val currentSettingsScreen by rememberUpdatedState(settingsScreen)
                val settingsPage = remember {
                    movableContentOf { pageModifier: Modifier, paneRole: SettingsPaneRole, selectedDestination: String? ->
                        currentSettingsScreen(pageModifier, paneRole, selectedDestination, null)
                    }
                }
                if (useExpandedSettingsListDetail(expandedWindowLayout, state.tabletLayoutMode)) {
                    // M3224_SETTINGS_LIST_DETAIL_V1 (#224, owner): the areas on the
                    // left, the chosen area on the right.
                    var selectedSettingsArea by rememberSaveable {
                        mutableStateOf(
                            openSettingsPage.takeIf { it != SettingsDestination.ROOT.name }
                                ?: settingsRootDestinations.first().name,
                        )
                    }
                    LaunchedEffect(requestedSettingsDestinationName) {
                        if (requestedSettingsDestinationName != SettingsDestination.ROOT.name) {
                            selectedSettingsArea = requestedSettingsDestinationName
                            requestedSettingsDestinationName = SettingsDestination.ROOT.name
                        }
                    }
                    ExpandedListDetailSurface(
                        scaffoldPadding = padding,
                        listTitle = stringResource(R.string.all_settings),
                        listSubtitle = null,
                        showListHeader = false,
                        listContent = { listModifier ->
                            // PRERELEASE01_THE_LIST_MARKS_THE_AREA_OF_A_SUB_PAGE_V1: a sub-page kept
                            // across a fold (Video, Diagnostics...) marks the area that holds it.
                            settingsScreen(listModifier, SettingsPaneRole.LIST, settingsRootAreaOf(selectedSettingsArea, settingsRootDestinations)) { area ->
                                selectedSettingsArea = area
                            }
                        },
                        detailContent = { detailModifier ->
                            settingsPage(detailModifier, SettingsPaneRole.DETAIL, selectedSettingsArea)
                        },
                    )
                } else {
                    ExpandedContextSurface(
                        scaffoldPadding = padding,
                        expanded = expandedWindowLayout,
                        maxWidth = ExpandedContextUtilityMaxWidth,
                    ) { contextModifier ->
                        singleSettingsStart = remember { openSettingsPage }
                        settingsPage(contextModifier, SettingsPaneRole.SINGLE, null)
                    }
                }
            }
        }
        SecondaryDestination.HELP -> ExpandedContextSurface(
            scaffoldPadding = padding,
            expanded = expandedWindowLayout,
            maxWidth = ExpandedContextUtilityMaxWidth,
        ) { contextModifier ->
            // DIAGNOSTICSAREA01_DIAGNOSTICS_IS_A_SETTINGS_AREA_V1: Diagnostics is its own Settings
            // area; Help opens no copy of the way in.
            HelpScreen(
                modifier = contextModifier,
                onBack = state::closeSecondary,
            )
        }
        SecondaryDestination.COMMUNITY_EXPLORE ->
            screenStateHolder.SaveableStateProvider("community-explore") {
                ExpandedContextSurface(
                    scaffoldPadding = padding,
                    expanded = expandedWindowLayout,
                    maxWidth = ExpandedContextDiscoveryMaxWidth,
                ) { contextModifier ->
                    ExploreCommunitiesScreen(
                    modifier = contextModifier,
                    state = state,
                    redditSubscriptionsState =
                        redditSubscriptionsState,
                    onLoadRedditSubscriptions =
                        onLoadRedditSubscriptions,
                    redditCommunityDiscoveryState =
                        redditCommunityDiscoveryState,
                    onLoadRedditCommunityDiscovery =
                        onLoadRedditCommunityDiscovery,
                    communityMembershipState =
                        communityMembershipState,
                    onChangeCommunityMembership =
                        onChangeCommunityMembership,
                    onBack = state::closeSecondary,
                    )
                }
            }
    }
}

private const val SETTINGS_STATE_KEY = "settings"

/** The root area that holds [page] ([page] itself when it is a root area). */
internal fun settingsRootAreaOf(page: String, rootAreas: List<SettingsDestination>): String {
    var current = SettingsDestination.fromName(page)
    repeat(8) {
        if (current in rootAreas || current == SettingsDestination.ROOT) return current.name
        current = settingsDestinationParent(current)
    }
    return page
}
