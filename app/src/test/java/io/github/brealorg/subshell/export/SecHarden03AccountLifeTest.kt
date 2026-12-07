package io.github.brealorg.subshell.export

import android.app.Application
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.account.MessageReplyChannel
import io.github.brealorg.subshell.data.auth.AuthAccountIdentity
import io.github.brealorg.subshell.data.auth.AuthProfileHistoryCapability
import io.github.brealorg.subshell.data.auth.AuthSessionResult
import io.github.brealorg.subshell.data.auth.OAuthClientMode
import io.github.brealorg.subshell.data.auth.OAuthProvider
import io.github.brealorg.subshell.data.auth.OAuthTokenSet
import io.github.brealorg.subshell.data.auth.StoredOAuthSession
import io.github.brealorg.subshell.data.auth.reddit.RedditDataExportAccess
import io.github.brealorg.subshell.data.auth.reddit.RedditDataExportReader
import io.github.brealorg.subshell.data.cache.CachePayloadSeal
import io.github.brealorg.subshell.data.cache.CipherCachePayloadSeal
import io.github.brealorg.subshell.data.network.JsonGetRequest
import io.github.brealorg.subshell.data.network.NetworkEndpoint
import io.github.brealorg.subshell.data.network.NetworkResult
import io.github.brealorg.subshell.inbox.ConversationReplyTarget
import io.github.brealorg.subshell.inbox.ConversationReplyTargets
import io.github.brealorg.subshell.inbox.conversationShortcutId
import io.github.brealorg.subshell.inbox.forgetInboxNotificationsForAccount
import io.github.brealorg.subshell.ui.PostComposerDraft
import io.github.brealorg.subshell.ui.SubshellState
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** SECHARDEN03 (security audit run 1, h08/h12): what a logout leaves of the account. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecHarden03AccountLifeTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val sealBefore = CachePayloadSeal.production

    @Before
    fun softwareSeal() {
        CachePayloadSeal.production = { CipherCachePayloadSeal(io.github.brealorg.subshell.data.cache.SoftwareAesCipher(keyByte = 1)) }
    }

    @After
    fun restoreSeal() {
        CachePayloadSeal.production = sealBefore
    }

    // SECHARDEN03_A_LOGOUT_STOPS_THE_ACCOUNTS_EXPORT_V1
    @Test
    fun anExportWhoseAccountLeftReadsNothingMore() = runBlocking {
        var signedIn = true
        var sent = 0
        val capability = object : AuthProfileHistoryCapability {
            override suspend fun ensureAuthorized(accountStableId: String): AuthSessionResult =
                if (signedIn) AuthSessionResult.Authenticated(session()) else AuthSessionResult.ReauthenticationRequired
        }
        val calls = OkHttpClient.Builder().addInterceptor { chain ->
            sent += 1
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"kind":"Listing","data":{"after":null,"children":[]}}""".toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val access = RedditDataExportReader(calls, NetworkEndpoint.https("https://oauth.reddit.com/"), "test-agent", capability)
            .open("reddit:me") as RedditDataExportAccess.Granted

        assertTrue(access.fetch(JsonGetRequest(pathSegments = listOf("user", "me", "saved"))) is NetworkResult.Success)
        signedIn = false
        val after = access.fetch(JsonGetRequest(pathSegments = listOf("user", "me", "upvoted")))
        assertEquals(401, (after as NetworkResult.HttpFailure).statusCode)
        assertEquals(1, sent)
    }

    // SECHARDEN03_EACH_ACCOUNT_STAGES_ITS_OWN_EXPORT_V1: "Aa" and "BB" share a String.hashCode.
    @Test
    fun accountsWhoseIdsShareAHashStageApart() {
        assertEquals("Aa".hashCode(), "BB".hashCode())
        assertNotEquals(exportStagingName("Aa"), exportStagingName("BB"))
    }

    // SECHARDEN03_LOGOUT_TAKES_THE_ACCOUNTS_CONVERSATIONS_V1
    @Test
    fun aLogoutTakesTheAccountsReplyTargetsAndConversationShortcuts() {
        fun target(event: String, account: String) = ConversationReplyTarget(
            eventKey = event,
            accountStableId = account,
            inboxItemId = "t4_x",
            parentFullname = "t4_x",
            channel = MessageReplyChannel.PRIVATE_MESSAGE_THREAD,
            notificationId = event.hashCode(),
        )
        ConversationReplyTargets.put(context, target("gone-event", "reddit:gone"))
        ConversationReplyTargets.put(context, target("kept-event", "reddit:kept"))
        listOf("reddit:gone", "reddit:kept").forEach { account ->
            ShortcutManagerCompat.pushDynamicShortcut(
                context,
                ShortcutInfoCompat.Builder(context, conversationShortcutId(account, "alice"))
                    .setShortLabel("alice")
                    .setIntent(android.content.Intent(android.content.Intent.ACTION_VIEW))
                    .build(),
            )
        }

        forgetInboxNotificationsForAccount(context, "reddit:gone")

        assertNull(ConversationReplyTargets.get(context, "gone-event"))
        assertNotNull(ConversationReplyTargets.get(context, "kept-event"))
        val ids = ShortcutManagerCompat.getDynamicShortcuts(context).map { it.id }
        assertTrue(ids.toString(), ids.none { it.startsWith("conversation:reddit:gone:") })
        assertTrue(ids.toString(), ids.any { it.startsWith("conversation:reddit:kept:") })
    }

    // SECHARDEN03_A_LOGGED_OUT_ACCOUNTS_DRAFTS_GO_WITH_IT_V1
    @Test
    fun aLoggedOutAccountsDraftsGoAndOthersStay() {
        val state = SubshellState()
        state.postComposerDrafts.clear()
        state.postComposerDrafts += PostComposerDraft(accountStableId = "reddit:gone", title = "Mine")
        state.postComposerDrafts += PostComposerDraft(accountStableId = "reddit:kept", title = "Theirs")

        state.forgetLoggedOutAccountDrafts("reddit:gone")

        assertEquals(listOf("reddit:kept"), state.postComposerDrafts.map { it.accountStableId })
    }

    private fun session() = StoredOAuthSession(
        provider = OAuthProvider.REDDIT,
        tokens = OAuthTokenSet("access-value", "refresh", "bearer", "history read", Long.MAX_VALUE),
        identity = AuthAccountIdentity(providerAccountId = "t2me", username = "me"),
        clientMode = OAuthClientMode.REDREADER_COMPATIBILITY,
    )
}
