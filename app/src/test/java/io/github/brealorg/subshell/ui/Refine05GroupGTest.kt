package io.github.brealorg.subshell.ui

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.communityposts.COMMUNITY_POSTS_NOTIFICATION_CHANNEL_ID
import io.github.brealorg.subshell.data.SampleData
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.account.AccountSessionState
import io.github.brealorg.subshell.data.account.AccountSessionSummary
import io.github.brealorg.subshell.data.account.ModeratorLogUiState
import io.github.brealorg.subshell.data.account.ModeratorUserManagementUiState
import io.github.brealorg.subshell.data.account.RedditBannedUser
import io.github.brealorg.subshell.data.account.RedditModeratorLogEntry
import io.github.brealorg.subshell.data.account.RedditModeratorQueueItem
import io.github.brealorg.subshell.data.account.RedditModeratorQueueKind
import io.github.brealorg.subshell.data.account.RedditSavedHistoryUiItem
import io.github.brealorg.subshell.data.account.SavedLibraryUiEntry
import io.github.brealorg.subshell.data.account.localFixtureAccountSummaries
import io.github.brealorg.subshell.export.RedditDataExportStatus
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.model.ActivityKind
import io.github.brealorg.subshell.model.InboxItem
import io.github.brealorg.subshell.offline.OfflineChoices
import io.github.brealorg.subshell.offline.OfflineChoicesStore
import io.github.brealorg.subshell.offline.OfflineReadingController
import io.github.brealorg.subshell.offline.communityOfflineSource
import io.github.brealorg.subshell.ui.components.LocalModeratorLog
import io.github.brealorg.subshell.ui.components.LocalModeratorQuickActions
import io.github.brealorg.subshell.ui.components.LocalModeratorUserManagement
import io.github.brealorg.subshell.ui.components.ModeratorLogDialog
import io.github.brealorg.subshell.ui.components.ModeratorLogEntryPoints
import io.github.brealorg.subshell.ui.components.ModeratorQueueItemActions
import io.github.brealorg.subshell.ui.components.ModeratorQuickActionsEntryPoints
import io.github.brealorg.subshell.ui.components.ModeratorUserManagementDialog
import io.github.brealorg.subshell.ui.components.ModeratorUserManagementEntryPoints
import io.github.brealorg.subshell.ui.components.savedFolderShownSize
import io.github.brealorg.subshell.ui.screens.NewPostNotificationsSettingsScreen
import io.github.brealorg.subshell.ui.screens.OfflineReadingRuntime
import io.github.brealorg.subshell.ui.screens.OfflineReadingSettingsScreen
import io.github.brealorg.subshell.ui.screens.RedditDataExportRow
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import io.github.brealorg.subshell.widget.InboxWidgetContent
import io.github.brealorg.subshell.widget.inboxWidgetContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** REFINE05 G (refine map 2): twins that differed now behave alike. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class Refine05GroupGTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val alice = AccountSessionSummary(
        stableId = "reddit:alice",
        username = "alice",
        source = AccountSessionSource.AUTHENTICATED,
        state = AccountSessionState.CONNECTED,
        providerLabel = "Reddit",
    )
    private val tag = UserTag(label = "Repeat spammer")

    private fun shown(text: String) =
        composeRule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size

    private fun signedInState() = SubshellState(
        initialAccountSessions = localFixtureAccountSummaries(listOf("root")) + alice,
        initialActiveAccountId = alice.stableId,
        initialInteractionSideConfigured = true,
    )

    // G1
    @Test
    fun theQueueSheetOffersChangeFlairForAPostOnly() {
        val passed = mutableListOf<(() -> Unit)?>()
        val entries = ModeratorQuickActionsEntryPoints(
            canModerate = { true },
            moderate = { _, _ -> },
            requestRemoval = { _, _ -> },
            openSheet = { _, changeFlair, _, _ -> passed += changeFlair },
        )
        val post = RedditModeratorQueueItem("t3_abc", RedditModeratorQueueKind.POST, "subshell", "someone", "A post")
        val comment = RedditModeratorQueueItem("t1_def", RedditModeratorQueueKind.COMMENT, "subshell", "someone", "A comment")
        val item = mutableStateOf(post)
        composeRule.setContent {
            SubshellTheme {
                CompositionLocalProvider(LocalModeratorQuickActions provides entries) {
                    ModeratorQueueItemActions(item.value, inProgress = false, onChangeFlair = {})
                }
            }
        }
        fun openSheet() {
            composeRule.onAllNodes(hasContentDescription("More moderator actions")).onFirst()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()
        }
        openSheet()
        item.value = comment
        composeRule.waitForIdle()
        openSheet()

        assertEquals(2, passed.size)
        assertNotNull(passed[0])
        assertNull(passed[1])
    }

    // G2
    @Test
    fun theBannedListShowsThePrivateNote() {
        val entries = ModeratorUserManagementEntryPoints(userTagFor = { name -> tag.takeIf { name == "spammer" } })
        composeRule.setContent {
            SubshellTheme {
                CompositionLocalProvider(LocalModeratorUserManagement provides entries) {
                    ModeratorUserManagementDialog(
                        accountStableId = "reddit:me",
                        activeUsername = "me",
                        state = ModeratorUserManagementUiState(
                            visible = true,
                            accountStableId = "reddit:me",
                            communityName = "subshell",
                            bannedUsers = listOf(RedditBannedUser("spammer")),
                            loaded = true,
                        ),
                        onRefresh = {},
                        onAppend = {},
                        onMutate = {},
                        onMutateMuted = {},
                        onMutateApproved = {},
                        onAuthorize = {},
                        onDismiss = {},
                        embeddedInModToolsWorkspace = true,
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(1, shown("Repeat spammer"))
    }

    @Test
    fun theModLogShowsThePrivateNoteOfTheTarget() {
        val entries = ModeratorLogEntryPoints(userTagFor = { name -> tag.takeIf { name == "spammer" } })
        composeRule.setContent {
            SubshellTheme {
                CompositionLocalProvider(LocalModeratorLog provides entries) {
                    ModeratorLogDialog(
                        accountStableId = "reddit:me",
                        state = ModeratorLogUiState(
                            visible = true,
                            accountStableId = "reddit:me",
                            communityName = "subshell",
                            entries = listOf(
                                RedditModeratorLogEntry(
                                    id = "ModAction_1",
                                    communityName = "subshell",
                                    moderatorName = "mod_one",
                                    action = "banuser",
                                    targetAuthor = "spammer",
                                ),
                            ),
                            loaded = true,
                        ),
                        onRefresh = {},
                        onAppend = {},
                        onAuthorize = {},
                        onDismiss = {},
                        embeddedInModToolsWorkspace = true,
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(1, shown("Repeat spammer"))
    }

    // G3
    @Test
    fun theInboxWidgetLeavesOutDismissedActivityAndSaysHowOld() {
        fun item(id: String, kind: ActivityKind, created: Long) =
            InboxItem(id = id, kind = kind, title = "t", sender = "s", age = "1h", preview = "p", unread = true, createdEpochSeconds = created)
        val content = inboxWidgetContent(
            accountStableId = "reddit:alice",
            items = listOf(
                item("kept", ActivityKind.REPLY, 2_000),
                item("dismissed", ActivityKind.REPLY, 2_000),
                item("cleared", ActivityKind.MENTION, 900),
                item("message", ActivityKind.MESSAGE, 900),
            ),
            locallySeenIds = emptySet(),
            hidesContent = false,
            updatedEpochMs = 1_700_000_000_000L,
            dismissedActivityIds = setOf("dismissed"),
            activityClearBoundaryEpochSeconds = 1_000,
        ) as InboxWidgetContent.Shown
        assertEquals(listOf("kept", "message"), content.rows.map { it.id })
        assertEquals(2, content.unreadCount)
        assertEquals(1_700_000_000_000L, content.updatedEpochMs)
    }

    // G4
    @Test
    fun newPostsSaysAndroidTurnedTheCategoryOff() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(COMMUNITY_POSTS_NOTIFICATION_CHANNEL_ID, "New posts", NotificationManager.IMPORTANCE_NONE),
        )
        val state = signedInState()
        state.setWatchingCommunityPosts("kotlin", watch = true)
        composeRule.setContent { SubshellTheme { NewPostNotificationsSettingsScreen(state = state, onBack = {}) } }
        composeRule.waitForIdle()
        assertEquals(1, shown("Android has turned off new-post notifications"))
    }

    @Test
    fun newPostsSaysAndroidTurnedAllNotificationsOff() {
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val state = signedInState()
        state.setWatchingCommunityPosts("kotlin", watch = true)
        composeRule.setContent { SubshellTheme { NewPostNotificationsSettingsScreen(state = state, onBack = {}) } }
        composeRule.waitForIdle()
        assertEquals(1, shown("Android has turned off notifications"))
    }

    // G5
    @Test
    fun theFolderSheetCountsOnlyWhatTheFolderShows() {
        val shownPost = SampleData.posts[0]
        val hiddenPost = SampleData.posts[1]
        val entries = listOf(
            SavedLibraryUiEntry(RedditSavedHistoryUiItem.PostItem("t3_shown", shownPost), folderIds = setOf("f")),
            SavedLibraryUiEntry(RedditSavedHistoryUiItem.PostItem("t3_hidden", hiddenPost), folderIds = setOf("f")),
            SavedLibraryUiEntry(RedditSavedHistoryUiItem.PostItem("t3_other", shownPost), folderIds = setOf("g")),
        )
        assertEquals(1, savedFolderShownSize(entries, "f") { it.fullname != "t3_hidden" })
    }

    // G6
    @Test
    fun aHiddenCommunitySavedByHandDoesNotOpen() {
        ensureWorkManagerInitialized(context)
        val sealBefore = io.github.brealorg.subshell.data.cache.CachePayloadSeal.production
        io.github.brealorg.subshell.data.cache.CachePayloadSeal.production = {
            io.github.brealorg.subshell.data.cache.CipherCachePayloadSeal(io.github.brealorg.subshell.data.cache.SoftwareAesCipher(keyByte = 1))
        }
        val store = OfflineChoicesStore(context)
        store.forgetAccount(alice.stableId)
        try {
            val _ = store.update(alice.stableId) {
                OfflineChoices(sources = listOf(communityOfflineSource("secretsub").copy(everyNight = false)))
            }
            val state = signedInState()
            state.toggleHiddenCommunity("secretsub")
            composeRule.setContent {
                SubshellTheme {
                    OfflineReadingSettingsScreen(
                        state = state,
                        runtime = OfflineReadingRuntime(),
                        onBack = {},
                        controllerOverride = OfflineReadingController(context, kotlinx.coroutines.Dispatchers.Main.immediate),
                    )
                }
            }
            composeRule.waitForIdle()
            val lists = composeRule.onAllNodes(hasScrollToNodeAction())
            for (index in 0 until lists.fetchSemanticsNodes().size) {
                if (runCatching { lists[index].performScrollToNode(hasText("Hidden community")) }.isSuccess) break
            }
            composeRule.waitForIdle()
            assertEquals(1, shown("Hidden community"))
            assertEquals(0, composeRule.onAllNodes(hasText("Hidden community") and hasClickAction()).fetchSemanticsNodes().size)
        } finally {
            store.forgetAccount(alice.stableId)
            io.github.brealorg.subshell.data.cache.CachePayloadSeal.production = sealBefore
        }
    }

    // G7
    @Test
    fun theExportRowStopsARunningExportAndOpensASavedOne() {
        val status = mutableStateOf<RedditDataExportStatus?>(RedditDataExportStatus.Running(done = 2, total = 11))
        var started = 0
        var stopped = 0
        var downloads = 0
        composeRule.setContent {
            SubshellTheme {
                RedditDataExportRow(
                    status = status.value,
                    onExport = { started += 1 },
                    onStop = { stopped += 1 },
                    onOpenDownloads = { downloads += 1 },
                )
            }
        }
        fun click(text: String) {
            composeRule.onAllNodes(hasText(text) and hasClickAction()).onFirst().performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()
        }
        click("Export your Reddit data")
        assertEquals(1, shown("Stop the export?"))
        click("Stop")
        assertEquals(1, stopped)
        assertEquals(0, started)

        status.value = RedditDataExportStatus.Saved("Downloads/subshell/x.zip", items = 3, incompleteLists = 0)
        composeRule.waitForIdle()
        click("Export your Reddit data")
        click("Open Downloads")
        assertEquals(1, downloads)
        assertEquals(0, started)
    }

    @Test
    fun aRunningExportIsShownOverAFinishedOne() {
        val finished = androidx.work.WorkInfo(
            java.util.UUID.randomUUID(),
            androidx.work.WorkInfo.State.SUCCEEDED,
            emptySet(),
            androidx.work.Data.Builder().putString("account", "reddit:alice").putString("location", "Downloads/x.zip").build(),
        )
        val running = androidx.work.WorkInfo(java.util.UUID.randomUUID(), androidx.work.WorkInfo.State.RUNNING, emptySet())
        assertEquals(
            true,
            io.github.brealorg.subshell.export.exportStatusOf(listOf(running, finished), "reddit:alice") is RedditDataExportStatus.Running,
        )
    }
}
