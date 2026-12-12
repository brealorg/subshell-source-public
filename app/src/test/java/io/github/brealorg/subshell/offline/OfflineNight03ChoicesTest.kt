package io.github.brealorg.subshell.offline

import android.app.Application
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkInfo
import androidx.work.WorkManager
import io.github.brealorg.subshell.data.RedditFeedSort
import io.github.brealorg.subshell.data.cache.CachePayloadSeal
import io.github.brealorg.subshell.data.cache.CipherCachePayloadSeal
import io.github.brealorg.subshell.data.cache.SoftwareAesCipher
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** OFFLINENIGHT02/03: the chosen sources, where they are stored, and what the night waits for. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OfflineNight03ChoicesTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val preferences = context.getSharedPreferences("offline-choices-test", 0)
    private val store = OfflineChoicesStore(preferences)

    private val sealBefore = CachePayloadSeal.production

    @Before
    fun seal() {
        CachePayloadSeal.production = { CipherCachePayloadSeal(SoftwareAesCipher(keyByte = 1)) }
    }

    @After
    fun unseal() {
        CachePayloadSeal.production = sealBefore
    }

    private fun community(name: String) = communityOfflineSource(name)

    @Test
    fun nothingIsSavedUntilTheReaderTurnsItOn() {
        val choices = OfflineChoices().adding(community("space"))
        assertEquals(1, choices.nightly.size)
        assertEquals(emptyList<OfflineSource>(), choices.due)
        assertEquals(1, choices.copy(enabled = true).due.size)
    }

    @Test
    fun tenSourcesAreSavedEveryNightAndTheSameOneOnlyOnce() {
        var choices = OfflineChoices()
        repeat(12) { choices = choices.adding(community("sub$it")) }
        assertEquals(MAX_OFFLINE_SOURCES, choices.nightly.size)
        assertSame("another spelling is the same community", choices, choices.adding(community("r/SUB1")))

        // A feed saved by hand does not take a place, and keeps its copy when it is chosen.
        val byHand = community("hand").copy(everyNight = false, savedAtEpochMillis = 7L)
        val withHand = OfflineChoices(sources = listOf(byHand))
        assertEquals(0, withHand.nightly.size)
        assertEquals(7L, withHand.adding(community("hand")).nightly.single().savedAtEpochMillis)
    }

    @Test
    fun eachKindIsReadAsItself() {
        assertEquals(RedditFeedSort.BEST, OfflineSource(OfflineSourceKind.MAIN_FEED, "HOME").readTarget()?.sort)
        assertEquals(RedditFeedSort.HOT, OfflineSource(OfflineSourceKind.MAIN_FEED, "ALL").readTarget()?.sort)
        assertEquals("space", community("r/space").readTarget()?.communityName)
        assertEquals("/user/me/m/x/", OfflineSource(OfflineSourceKind.CUSTOM_FEED, "/user/me/m/x/").readTarget()?.customFeedPath)
        assertNull("from a later version", OfflineSource(OfflineSourceKind.MAIN_FEED, "FRONT").readTarget())
        assertEquals(offlineSourceKey(OfflineSourceKind.CUSTOM_FEED, "/user/Me/m/x"), offlineSourceKey(OfflineSourceKind.CUSTOM_FEED, "/user/me/m/x/"))
    }

    @Test
    fun theChoicesBelongToTheAccountAndGoWithIt() {
        val _ = store.update("reddit:me") { it.copy(enabled = true, keep = OfflineKeep.MONTH).adding(community("space")) }
        val stored = requireNotNull(OfflineChoicesStore(preferences).readOrNull("reddit:me"))
        assertEquals(OfflineKeep.MONTH, stored.keep)
        assertEquals("r:space", stored.sources.single().key)
        assertEquals(OfflineChoices(), store.readOrNull("reddit:other"))
        assertFalse("the key does not name the account", preferences.all.keys.any { "reddit:me" in it })

        store.forgetAccount("reddit:me")
        assertEquals(OfflineChoices(), store.readOrNull("reddit:me"))
    }

    @Test
    fun choicesThatCannotBeReadAreNotWrittenOver() {
        val _ = store.update("reddit:me") { it.copy(enabled = true) }
        val key = preferences.all.keys.single()
        preferences.edit().putString(key, "not json").commit()

        assertNull(store.readOrNull("reddit:me"))
        assertNull(store.update("reddit:me") { it.copy(enabled = false) })
        assertEquals("not json", preferences.getString(key, null))
    }

    @Test
    fun theNightWaitsForWifiAndTheChargerAndSaveNowForNeither() {
        val night = offlineSaveConstraints(atOnce = false)
        assertTrue(night.requiresCharging())
        assertTrue(requireNotNull(night.requiredNetworkRequest).hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
        assertFalse("a VPN counts", requireNotNull(night.requiredNetworkRequest).hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))

        val now = offlineSaveConstraints(atOnce = true)
        assertFalse(now.requiresCharging())
        assertFalse(requireNotNull(now.requiredNetworkRequest).hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
    }

    @Test
    fun theDailyJobStartsAtTwoAtNight() {
        val oslo = ZoneId.of("Europe/Oslo")
        assertEquals(60 * 60 * 1_000L, untilNightMillis(ZonedDateTime.of(2026, 12, 11, 1, 0, 0, 0, oslo)))
        assertEquals(24 * 60 * 60 * 1_000L, untilNightMillis(ZonedDateTime.of(2026, 12, 11, 2, 0, 0, 0, oslo)))
        assertEquals("the night the clocks change", 2 * 60 * 60 * 1_000L, untilNightMillis(ZonedDateTime.of(2026, 10, 25, 0, 0, 0, 0, oslo)))
    }

    @Test
    fun theSourcesWaitAsOneJobEachAndStopWithTheAccount() {
        ensureWorkManagerInitialized(context)
        val sealed = OfflineChoicesStore(context)
        val _ = sealed.update("reddit:me") { it.copy(enabled = true).adding(community("a")).adding(community("b")) }
        fun works(name: String) = WorkManager.getInstance(context).getWorkInfosForUniqueWork(name).get()
        fun waiting(name: String) = works(name).count { !it.state.isFinished }

        OfflineNight.sync(context, "reddit:me")
        assertEquals(1, waiting(OFFLINE_NIGHT_WORK))
        assertEquals("nothing is read before the night", 0, waiting(OFFLINE_SOURCES_WORK))

        OfflineNight.enqueueSources(context, "reddit:me", atOnce = false)
        assertEquals(2, waiting(OFFLINE_SOURCES_WORK))
        assertTrue(works(OFFLINE_SOURCES_WORK).filter { !it.state.isFinished }.all { it.constraints.requiresCharging() })

        // The next night takes the place of the one still waiting, with the sources chosen since.
        val _ = sealed.update("reddit:me") { it.adding(community("c")) }
        OfflineNight.enqueueSources(context, "reddit:me", atOnce = false)
        assertEquals(3, waiting(OFFLINE_SOURCES_WORK))

        kotlinx.coroutines.runBlocking { OfflineNight.forgetAccount(context, "reddit:me") }
        assertEquals(0, waiting(OFFLINE_SOURCES_WORK))
        assertEquals(OfflineChoices(), sealed.readOrNull("reddit:me"))
        assertTrue(works(OFFLINE_SOURCES_WORK).none { it.state == WorkInfo.State.RUNNING })
    }
}
