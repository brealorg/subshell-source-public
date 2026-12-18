package io.github.brealorg.subshell.auth


import android.app.Application
import io.github.brealorg.subshell.inbox.forgetInboxNotificationsForAccount
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.lifecycle.viewModelScope
import io.github.brealorg.subshell.data.account.AccountSessionDirectory
import io.github.brealorg.subshell.data.account.ConnectAccountUiState
import io.github.brealorg.subshell.data.auth.AuthBrowserLaunchResult
import io.github.brealorg.subshell.data.auth.AuthCapabilityAuthorizationOwner
import io.github.brealorg.subshell.data.auth.AuthCapabilityAuthorizationRoutingKind
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import io.github.brealorg.subshell.data.auth.AuthAccountSessionCoordinator
import io.github.brealorg.subshell.data.account.SharedPreferencesRedditFavoriteCommunityStore
import io.github.brealorg.subshell.data.auth.isBrowserEndedWithoutCallbackToken

// PLAINVIEWMODEL01_NO_ANDROIDVIEWMODEL_V1: a plain ViewModel given the
// Application by its factory (Google: avoid AndroidViewModel, hand
// dependencies in through a ViewModelProvider.Factory).
internal class AuthConnectViewModel internal constructor(
    private val application: Application,
    // HARNESS02_RUNTIME_SEAM_V1: tests inject a runtime; MainActivity passes the one
    // it got off the main thread (AUTHSTART01).
    runtimeOverride: AuthApplicationRuntime?,
) : ViewModel() {
    constructor(application: Application) : this(application, null)

    companion object {
        val Factory = factory(prepared = null)

        /** AUTHSTART01: [prepared] is the runtime MainActivity got off the main thread. */
        fun factory(prepared: AuthApplicationRuntime?) = viewModelFactory {
            initializer { AuthConnectViewModel(requireNotNull(this[APPLICATION_KEY]), prepared) }
        }
    }

    // AUTHSTART01_RUNTIME_PREPARED_OFF_MAIN_V1: MainActivity hands in the runtime
    // it got on IO; building it here is only for tests that pass none.
    private val runtime = runtimeOverride
        ?: AuthApplicationRuntimeFactory.create(application)

    // AUTHSPLIT01_ONE_OWNER_OF_THE_AUTH_RUNTIME_V1: the area ViewModels
    // (ModerationViewModel, …) share this runtime through their CreationExtras.
    internal val sharedRuntime = SharedAuthRuntime(runtime, application)

    private val connectFlow = runtime.connectFlow

    // LOW4_CONNECT_PHASE_RESTORED_OFF_MAIN_V1 (OCB-474): the flow starts IDLE
    // and reads a sign-in left waiting from the store off the main thread.
    init {
        viewModelScope.launch { connectFlow.reset() }
    }
    // USERSTATUS01A1_ACCOUNT_VISIBILITY_COORDINATOR_V1
    private val onlineVisibilityCoordinator = OnlineVisibilityCoordinator(
        scope = viewModelScope,
        service = runtime.onlineVisibilityService,
        activeAccountId = { runtime.accountSessionDirectory?.snapshot()?.activeAccountId },
    )
    val onlineVisibilityUiState = onlineVisibilityCoordinator.uiState
    fun openOnlineVisibility(account: String) = onlineVisibilityCoordinator.open(account)
    fun closeOnlineVisibility(account: String) = onlineVisibilityCoordinator.close(account)
    fun refreshOnlineVisibility(account: String) = onlineVisibilityCoordinator.refresh(account)
    fun proposeOnlineVisibility(account: String, desired: Boolean) = onlineVisibilityCoordinator.propose(account, desired)
    fun confirmOnlineVisibility(confirmation: io.github.brealorg.subshell.data.account.OnlineVisibilityConfirmation) =
        onlineVisibilityCoordinator.confirm(confirmation)
    fun cancelOnlineVisibilityConfirmation() = onlineVisibilityCoordinator.cancelConfirmation()

    init {
        viewModelScope.launch {
            runtime.accountSessionDirectory?.revision?.collect {
                onlineVisibilityCoordinator.accountChanged()
            }
        }
    }
    val accountSessionDirectory: AccountSessionDirectory?
        get() = runtime.accountSessionDirectory

    val redditUserAgent: String?
        get() = runtime.redditUserAgent

    fun logoutActiveAccount(onComplete: (Boolean) -> Unit) {
        val coordinator =
            runtime.accountSessionDirectory as? AuthAccountSessionCoordinator
        if (coordinator == null) {
            onComplete(false)
            return
        }
        viewModelScope.launch {
            // SECLEAD07_A_LOGOUT_FINISHES_ITS_CLEANUP_V1 (security audit run 1, lead 7): the account
            // left the registry before its notifications, cached rows and stores were forgotten,
            // in this activity's scope; a finished activity or a process death in between left
            // them for good. A marker is written first, the cleanup cannot be cancelled, and a
            // marker left behind is finished when the next one starts (see logoutCleanupMarkers).
            // SECLEAD07REVIEW01_THE_MARKER_NAMES_THE_ACCOUNT_THE_LOGOUT_REMOVES_V1: written under
            // the logout lock for the account it removes (the coordinator runs on its storage
            // dispatcher, off the main thread).
            var leaving: String? = null
            // CONC01_LOGOUT_RETHROWS_CANCELLATION_V1 (OCB-402)
            val logout = try {
                coordinator.logoutActive { account ->
                    leaving = account
                    logoutCleanupMarkers.mark(account)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            val cleared = logout?.localSessionCleared == true
            withContext(NonCancellable) {
                val marked = leaving
                when {
                    cleared -> {
                        logout.removedAccountStableId?.let { removed -> forgetLoggedOutAccount(removed) }
                        withContext(Dispatchers.IO) {
                            marked?.let(logoutCleanupMarkers::clear)
                            logout.removedAccountStableId?.let(logoutCleanupMarkers::clear)
                        }
                    }
                    // SECLEAD07REVIEW01_A_LOGOUT_THAT_FAILED_LATE_IS_FINISHED_V1: the logout threw,
                    // perhaps after the account left the registry; the marker is finished as at the
                    // next start (only when the registry was read).
                    logout == null && marked != null -> finishMarkedLogouts(coordinator, listOf(marked))
                    // Not cleared: the account is still signed in; nothing to finish.
                    else -> withContext(Dispatchers.IO) { marked?.let(logoutCleanupMarkers::clear) }
                }
            }
            if (cleared) {
                // AUTH08A1_LOGOUT_RESETS_CONNECT_FLOW_V1: the connect flow still
                // holds the phase of the account that was just logged out (a
                // completed connect stays CONNECTED). A state that no longer has
                // an account behind it must not keep speaking for one, so the
                // flow is put back to its stored initial phase; a pending
                // authorization survives because reset() restores from the store.
                connectFlow.reset()
            }
            onComplete(cleared)
        }
    }

    private val logoutCleanupMarkers = LogoutCleanupMarkers(application)

    // SECLEAD07_A_LOGOUT_FINISHES_ITS_CLEANUP_V1: a logout cut off after the account left the
    // registry is finished here; a marker whose account is still signed in is dropped.
    init {
        viewModelScope.launch {
            val pending = withContext(Dispatchers.IO) { logoutCleanupMarkers.pending() }
            if (pending.isEmpty()) return@launch
            val coordinator = runtime.accountSessionDirectory as? AuthAccountSessionCoordinator ?: return@launch
            withContext(NonCancellable) { finishMarkedLogouts(coordinator, pending) }
        }
    }

    /**
     * SECLEAD07REVIEW01_AN_UNREAD_REGISTRY_FORGETS_NOBODY_V1: an unreadable registry shows AUTH09's
     * fallback with no accounts; the markers then wait for a start that can read it, instead of
     * wiping a signed-in account's data.
     */
    private suspend fun finishMarkedLogouts(coordinator: AuthAccountSessionCoordinator, marked: List<String>) {
        val snapshot = coordinator.hydratedSnapshot()
        if (!coordinator.registryReadable) return
        val signedIn = snapshot.accounts.map { it.stableId }.toSet()
        marked.forEach { account ->
            if (account !in signedIn) forgetLoggedOutAccount(account)
            withContext(Dispatchers.IO) { logoutCleanupMarkers.clear(account) }
        }
    }

    private suspend fun forgetLoggedOutAccount(removed: String) {
        // ACCOUNT01_REACTION_CACHE_ACCOUNT_SCOPED_V1: account-scoped chat
        // presentation state goes with the account.
        runtime.directChatReactionPresentationCache?.removeAccount(removed)
        // OFFLINENIGHT02_LOGOUT_TAKES_THE_COPIES_V1: the sources, the saves under way and the pictures.
        io.github.brealorg.subshell.offline.OfflineNight.forgetAccount(application, removed)
        // MED4A_LOGOUT_REMOVES_ACCOUNT_CACHE_V1 (OCB-527)
        runtime.accountCacheRemover?.let { remover ->
            withContext(Dispatchers.IO) {
                runCatching { remover.removeAccount(removed) }
            }
        }
        // SAVEDAUDIT01_LOGOUT_TAKES_THE_SAVED_LIST_V1
        withContext(Dispatchers.IO) {
            runCatching {
                io.github.brealorg.subshell.data.cache.RedditSavedHistoryCacheStore(
                    java.io.File(
                        application.noBackupFilesDir,
                        io.github.brealorg.subshell.data.cache.SAVED_HISTORY_CACHE_DIRECTORY,
                    ),
                ).removeAccount(removed)
            }
        }
        // SAVEDLIBRARY01_LOGOUT_TAKES_THE_LIBRARY_V1: the saved items and the reader's folders.
        io.github.brealorg.subshell.bestEffort {
            io.github.brealorg.subshell.data.savedlibrary.SavedLibraryStore.of(application).forgetAccount(removed)
        }
        // INBOX08_LOGOUT_FORGETS_ACCOUNT_NOTIFICATIONS_V1 (#147)
        forgetInboxNotificationsForAccount(application, removed)
        // NOTIFAUDIT01_LOGOUT_FORGETS_COMMUNITY_NOTIFICATIONS_V1
        io.github.brealorg.subshell.communityposts.forgetCommunityPostNotificationsForAccount(application, removed)
        // REDDITFAV03_LOGOUT_FORGETS_REDDIT_FAVORITES_V1
        SharedPreferencesRedditFavoriteCommunityStore(application)
            .remove(removed)
        // SECHARDEN03REVIEW01: the stored post drafts go too (a logout finished from its marker after
        // a process death has no screen to take them); the screen's copy is cleared on its own path.
        withContext(Dispatchers.IO) {
            io.github.brealorg.subshell.bestEffort {
                val store = io.github.brealorg.subshell.data.drafts.ComposerDraftStore(
                    io.github.brealorg.subshell.data.privateprefs.SealedKeysPreferences.of(application),
                )
                val drafts = store.load()
                val kept = drafts.filterNot { draft -> draft.accountStableId?.trim() == removed.trim() }
                if (kept.size != drafts.size) {
                    val _ = store.save(kept)
                }
            }
        }
        // DIAGDETAIL02_THE_LOG_IS_SEALED_AND_LOCAL_V1: the detailed log shows what was read; it goes
        // with a logout (the reader's on/off choice stays).
        withContext(Dispatchers.IO) {
            io.github.brealorg.subshell.bestEffort {
                io.github.brealorg.subshell.data.diagnostics.DetailedDiagnosticLog.of(application).clearEntries()
            }
        }
        // SECHARDEN03_A_LOGOUT_STOPS_THE_ACCOUNTS_EXPORT_V1 (security audit run 1, h08/h12): an
        // export started before the logout no longer runs on with the old token.
        io.github.brealorg.subshell.bestEffort {
            androidx.work.WorkManager.getInstance(application)
                .cancelUniqueWork(io.github.brealorg.subshell.export.RedditDataExportScheduler.workName(removed))
        }
    }

    val uiState: StateFlow<ConnectAccountUiState>
        get() = connectFlow.uiState

    suspend fun beginConnect(): AuthBrowserLaunchResult =
        connectFlow.beginAuthorization()

    suspend fun beginReconnect(
        accountStableId: String,
    ): AuthBrowserLaunchResult =
        connectFlow.beginReauthentication(accountStableId)

    suspend fun beginWebSignInAgain(
        accountStableId: String,
    ): AuthBrowserLaunchResult =
        connectFlow.beginWebSignInAgain(accountStableId)

    fun browserLaunchFailed() {
        viewModelScope.launch { connectFlow.browserLaunchFailed() }
    }

    fun cancelConnect() {
        viewModelScope.launch { connectFlow.cancel() }
    }

    fun resetConnectState() {
        viewModelScope.launch { connectFlow.reset() }
    }

    fun handleCallbackResultToken(resultToken: String) {
        viewModelScope.launch {
            // SUBSHELL_AUTHCALLBACK04_ONE_ROUTING_SNAPSHOT_V1
            // One read of the pending and stored callback records decides
            // the route, so a store read that fails part-way can no longer
            // hand an owned callback to the connect flow: an unreadable
            // store resolves as INVALID.
            // LOW11_CALLBACK_ROUTING_READS_THE_STORE_OFF_MAIN_V1 (OCB-404): the
            // pending/callback records are decrypted on IO.
            val authorizationResolution = withContext(runtime.callbackRoutingDispatcher) {
                runtime.authorizationOwnerResolver?.currentResolution()
            }
            val authorizationRoute = authorizationResolution?.route
            if (authorizationRoute != null) {
                callbackOwnerRoute(authorizationRoute.owner)
                    .handle(resultToken, authorizationRoute.contextKey)
                return@launch
            }

            // SUBSHELL_AUTHCALLBACK02_OWNERLESS_TO_CONNECT_FLOW_V1
            // An owned callback has returned above. An owner-less one belongs
            // to the connect flow (login, reauthentication); an invalid
            // routing reaches nobody.
            if (
                authorizationResolution?.kind ==
                AuthCapabilityAuthorizationRoutingKind.INVALID
            ) {
                return@launch
            }

            // SUBSHELL_AUTHCALLBACK09_CANCEL_REACHES_ONLY_A_WAITING_LOGIN_V1
            // A browser that ended without a callback (closed, or failed:
            // AUTHCALLBACK11), with no authorization on record and no login
            // in progress, has nobody to reach; handing it to the connect
            // flow would reset an idle or connected flow.
            if (
                isBrowserEndedWithoutCallbackToken(resultToken) &&
                authorizationResolution?.kind !=
                AuthCapabilityAuthorizationRoutingKind.LEGACY_OWNERLESS &&
                !connectFlow.uiState.value.inProgress
            ) {
                return@launch
            }

            connectFlow.handleCallbackResultToken(resultToken)
        }
    }

    fun resumeStoredCallbackIfPresent() {
        viewModelScope.launch {
            // SUBSHELL_AUTHCALLBACK04_ONE_ROUTING_SNAPSHOT_V1
            // One read of the pending and stored callback records decides
            // the route, so a store read that fails part-way can no longer
            // hand an owned callback to the connect flow: an unreadable
            // store resolves as INVALID.
            // LOW11_CALLBACK_ROUTING_READS_THE_STORE_OFF_MAIN_V1 (OCB-404): the
            // pending/callback records are decrypted on IO.
            val authorizationResolution = withContext(runtime.callbackRoutingDispatcher) {
                runtime.authorizationOwnerResolver?.currentResolution()
            }
            val authorizationRoute = authorizationResolution?.route
            if (authorizationRoute != null) {
                callbackOwnerRoute(authorizationRoute.owner)
                    .resume(authorizationRoute.contextKey)
                return@launch
            }

            // SUBSHELL_AUTHCALLBACK02_OWNERLESS_TO_CONNECT_FLOW_V1
            // An owned callback has returned above. An owner-less one belongs
            // to the connect flow (login, reauthentication); an invalid
            // routing reaches nobody.
            if (
                authorizationResolution?.kind ==
                AuthCapabilityAuthorizationRoutingKind.INVALID
            ) {
                return@launch
            }

            connectFlow.resumeStoredCallbackIfPresent()
        }
    }

    /** The route an area ViewModel registered; none yet leaves the callback stored for its resume. */
    private fun registeredCapabilityRoute(owner: AuthCapabilityAuthorizationOwner): CapabilityCallbackRoute =
        sharedRuntime.capabilityRoute(owner) ?: CapabilityCallbackRoute(handle = { _, _ -> }, resume = { })

    // SUBSHELL_AUTHCALLBACK01_OWNER_ROUTE_TABLE_V1
    private fun callbackOwnerRoute(
        authorizationOwner: AuthCapabilityAuthorizationOwner,
    ): CapabilityCallbackRoute =
        when (authorizationOwner) {
            // AUTHSPLIT05: the reading coordinators (comment writes, votes, saves,
            // follows, content safety, profile history) live in ReadingViewModel,
            // which registers their routes.
            AuthCapabilityAuthorizationOwner.COMMENT_EDIT,
            AuthCapabilityAuthorizationOwner.COMMENT_DELETE,
            AuthCapabilityAuthorizationOwner.COMMENT_WRITE,
            AuthCapabilityAuthorizationOwner.POST_VOTE,
            AuthCapabilityAuthorizationOwner.POST_SAVE,
            AuthCapabilityAuthorizationOwner.POST_FOLLOW,
            AuthCapabilityAuthorizationOwner.CONTENT_SAFETY,
            AuthCapabilityAuthorizationOwner.PROFILE_HISTORY -> registeredCapabilityRoute(authorizationOwner)

            // AUTHSPLIT03: the post composing coordinators live in
            // PostComposerViewModel, which registers their routes.
            AuthCapabilityAuthorizationOwner.TEXT_POST_WRITE,
            AuthCapabilityAuthorizationOwner.POST_EDIT,
            AuthCapabilityAuthorizationOwner.POST_DELETE,
            AuthCapabilityAuthorizationOwner.POST_MANAGE,
            AuthCapabilityAuthorizationOwner.COMPOSER_FLAIR,
            AuthCapabilityAuthorizationOwner.COMPOSER_REQUIREMENTS -> registeredCapabilityRoute(authorizationOwner)

            // AUTHSPLIT01: the moderation owners' coordinators live in
            // ModerationViewModel, which registers their routes.
            AuthCapabilityAuthorizationOwner.MODERATION_ACTION,
            AuthCapabilityAuthorizationOwner.MODERATION_REASON,
            AuthCapabilityAuthorizationOwner.MODMAIL_READ,
            AuthCapabilityAuthorizationOwner.MODERATION_LOG,
            AuthCapabilityAuthorizationOwner.MODERATION_USERS,
            AuthCapabilityAuthorizationOwner.MODERATION_TEAM -> registeredCapabilityRoute(authorizationOwner)

            // AUTHSPLIT04: the community coordinators live in CommunitiesViewModel,
            // which registers their routes.
            AuthCapabilityAuthorizationOwner.COMMUNITY_MEMBERSHIP,
            AuthCapabilityAuthorizationOwner.REDDIT_FAVORITE,
            AuthCapabilityAuthorizationOwner.COMMUNITY_WIKI_READ,
            AuthCapabilityAuthorizationOwner.CUSTOM_FEED_WRITE -> registeredCapabilityRoute(authorizationOwner)

            // AUTHSPLIT02: the inbox coordinator lives in InboxViewModel, which
            // registers its route.
            AuthCapabilityAuthorizationOwner.INBOX_READ -> registeredCapabilityRoute(authorizationOwner)

        }

}
