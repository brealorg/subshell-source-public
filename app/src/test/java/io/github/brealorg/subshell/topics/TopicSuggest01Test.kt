package io.github.brealorg.subshell.topics

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.auth.reddit.readCommunityTexts
import io.github.brealorg.subshell.data.auth.reddit.readTextsInAll
import io.github.brealorg.subshell.data.network.NetworkEndpoint
import io.github.brealorg.subshell.data.network.SubshellHttpClient
import io.github.brealorg.subshell.data.network.SubshellNetworkJson
import io.github.brealorg.subshell.ui.communityTopicMatch
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** TOPICSUGGEST01: topics suggested from what the reader has muted. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TopicSuggest01Test {
    private val preferences = ApplicationProvider.getApplicationContext<Context>()
        .getSharedPreferences("topic_suggest_test", Context.MODE_PRIVATE)

    @Before
    fun setUp() {
        preferences.edit().clear().commit()
        CommunityTopics.clear()
        CommunityTopics.store = { preferences }
        TopicSuggestionAnswers.clear()
    }

    @After
    fun tearDown() {
        CommunityTopics.store = null
        CommunityTopics.clear()
        TopicSuggestionAnswers.clear()
    }

    private fun groups(topics: Set<String>, vararg muted: String, answered: Map<TopicGroup, TopicAnswer> = emptyMap()) =
        topicSuggestions(topics, muted.toList(), answered).map { it.group }

    @Test
    fun threeMutesOfOneSubjectSuggestItAndTwoDoNot() {
        assertEquals(emptyList<TopicGroup>(), groups(emptySet(), "anime_irl", "Animemes", "cooking"))
        val offered = topicSuggestions(emptySet(), listOf("anime_irl", "Animemes", "animegifs", "cooking"), emptyMap())
        assertEquals(listOf(TopicGroup.ANIME), offered.map { it.group })
        assertEquals(3, offered.single().mutedMatches)
    }

    @Test
    fun whatAMutedCommunitySaysCountsWhenItsNameSaysNothing() {
        assertEquals(emptyList<TopicGroup>(), groups(emptySet(), "Losercity", "furry_irl", "dragons"))
        CommunityTopics.record(listOf("losercity" to "Losercity | A place for furries", "dragons" to "Dragons | anthro art"))
        assertEquals(listOf(TopicGroup.FURRY), groups(emptySet(), "Losercity", "furry_irl", "dragons"))
    }

    @Test
    fun theReadersOwnTopicOffersItsRelatedWordsWithoutTheOnesChosen() {
        val offered = topicSuggestions(setOf("anime"), emptyList(), emptyMap())
        assertEquals(listOf(TopicGroup.ANIME, TopicGroup.ANIME_SERIES), offered.map { it.group })
        assertFalse("anime" in offered.first().words)
        assertTrue("manga" in offered.first().words)
        assertEquals(emptyList<TopicGroup>(), groups(setOf("politics")))
        assertEquals("every word chosen", emptyList<TopicGroup>(), groups(TopicGroup.VTUBER.words.toSet()))
    }

    @Test
    fun anAnsweredSuggestionStaysAwayAfterARestartAndUndoOpensItAgain() {
        TopicSuggestionAnswers.answer(TopicGroup.ANIME, refused = true)
        TopicSuggestionAnswers.clear()
        TopicSuggestionAnswers.ensureLoaded()
        val muted = arrayOf("anime_irl", "Animemes", "animegifs")
        assertEquals(TopicAnswer(TopicGroup.ANIME.words.toSet(), refused = true), TopicSuggestionAnswers.answered[TopicGroup.ANIME])
        assertEquals(emptyList<TopicGroup>(), groups(emptySet(), *muted, answered = TopicSuggestionAnswers.answered))
        TopicSuggestionAnswers.undo(TopicGroup.ANIME, null)
        assertEquals(listOf(TopicGroup.ANIME), groups(emptySet(), *muted, answered = TopicSuggestionAnswers.answered))
    }

    @Test
    fun wordsAddedToAGroupLaterAreOfferedToThoseWhoAcceptedIt() {
        val muted = listOf("Hololive", "HololiveEN", "vtubers")
        fun offered(refused: Boolean) = topicSuggestions(
            topics = setOf("vtuber"),
            muted = muted,
            answered = mapOf(TopicGroup.VTUBER to TopicAnswer(setOf("vtuber", "vtubers"), refused)),
        )
        assertEquals(listOf("hololive", "nijisanji"), offered(refused = false).single().words)
        assertEquals("refused", emptyList<TopicSuggestion>(), offered(refused = true))
    }

    @Test
    fun anEarlierAnswerCanBeTakenBack() {
        val muted = listOf("anime_irl", "Animemes", "animegifs")
        assertEquals(0, earlierTopicSuggestions(emptySet(), muted, TopicSuggestionAnswers.answered))
        TopicSuggestionAnswers.answer(TopicGroup.ANIME, refused = true)
        assertEquals(1, earlierTopicSuggestions(emptySet(), muted, TopicSuggestionAnswers.answered))
        // Every word is a topic: there is nothing left to suggest again.
        assertEquals(0, earlierTopicSuggestions(TopicGroup.ANIME.words.toSet(), muted, mapOf(TopicGroup.ANIME to TopicAnswer(emptySet(), false))))
        TopicSuggestionAnswers.reopenAll()
        assertEquals(listOf(TopicGroup.ANIME), topicSuggestions(emptySet(), muted, TopicSuggestionAnswers.answered).map { it.group })
    }

    /** REDDIT_LEAVES_OUT_MUTED_COMMUNITIES: without a topic too, first in line, one list per paging session. */
    @Test
    fun allLeavesOutTheMutedCommunities() {
        CommunityTopics.configure(emptySet(), emptySet(), joined = setOf("joinedone"), muted = listOf("Naruto", "joinedone", "u_someone"))
        assertEquals(listOf("naruto", "joinedone"), CommunityTopics.excludedForRequest())
        CommunityTopics.keepExclusions("t3_last", CommunityTopics.excludedForRequest())
        CommunityTopics.record(listOf("animemes" to "Anime", "naruto" to "anime"))
        CommunityTopics.configure(setOf("anime"), emptySet(), emptySet(), muted = listOf("Naruto"))
        assertEquals("a next page", listOf("naruto", "joinedone"), CommunityTopics.excludedForRequest(cursor = "t3_last"))
        assertEquals(listOf("naruto", "animemes"), CommunityTopics.excludedForRequest())
        CommunityTopics.configure(emptySet(), emptySet(), emptySet(), muted = (1..900).map { "community_$it" })
        assertEquals(true, CommunityTopics.excludedForRequest().let { it.size in 200..400 && it.joinToString("-").length <= 4_500 })
        CommunityTopics.configure(emptySet(), emptySet(), emptySet())
        assertEquals("unmuted", emptyList<String>(), CommunityTopics.excludedForRequest())
    }

    @Test
    fun whatItWouldAlsoHideLeavesOutWhatIsMutedJoinedKeptHiddenAlreadyOrNsfw() {
        CommunityTopics.recordKnown(
            listOf("anime", "animegifs", "animenews", "animemes", "manhwa", "cooking").map { it to CommunityTopics.Known(it) } +
                ("animensfw" to CommunityTopics.Known("anime", over18 = true)),
        )
        fun hides(showNsfw: Boolean) = topicSuggestionAlsoHides(
            words = listOf("anime", "manhwa"),
            muted = listOf("Anime"),
            topics = setOf("manhwa"),
            exceptions = setOf("animegifs"),
            joined = setOf("animenews"),
            showNsfw = showNsfw,
        )
        assertEquals(listOf("animemes"), hides(showNsfw = false))
        assertEquals(listOf("animemes", "animensfw"), hides(showNsfw = true))
    }

    @Test
    fun aMuteOffersItsTopicOnceOnlyWhenItMakesThePattern() {
        val muted = listOf("anime_irl", "Animemes", "animegifs", "cooking")
        assertNull("not about it", topicGroupToOfferAfterMute("cooking", emptySet(), muted))
        assertNull("two are no pattern", topicGroupToOfferAfterMute("Animemes", emptySet(), muted.take(2)))
        assertNull("already a topic", topicGroupToOfferAfterMute("animegifs", setOf("anime"), muted))
        assertEquals(TopicGroup.ANIME, topicGroupToOfferAfterMute("animegifs", emptySet(), muted)?.group)
        assertNull("once", topicGroupToOfferAfterMute("animegifs", emptySet(), muted))
        TopicSuggestionAnswers.clear()
        assertNull("once, also after a restart", topicGroupToOfferAfterMute("animegifs", emptySet(), muted))
    }

    /** Real titles and descriptions from All (2026-12-19), right and wrong. */
    @Test
    fun theWordsMatchWhatTheyWereMeasuredOn() {
        fun names(group: TopicGroup, name: String, text: String) = communityTopicMatch(name, text, group.words) != null
        assertTrue(names(TopicGroup.ANIME_SERIES, "Naruto", "Boruto: Naruto Next Generations | Everything related"))
        assertFalse(names(TopicGroup.ANIME, "Naruto", "Boruto: Naruto Next Generations | Everything related"))
        assertTrue(names(TopicGroup.ANIME_SERIES, "ReZero", "Re:Zero − Starting Life in Another World | "))
        assertTrue(names(TopicGroup.GACHA, "ZZZ_Official", "Zenless Zone Zero | "))
        assertTrue(names(TopicGroup.VTUBER, "NinomaeInanis", "Ninomae Ina'nis | hololive English"))
        listOf("cooking" to "Cooking | Recipes", "nostalgia" to "Nostalgia | No anime", "Baking" to "The Baking sub-reddit | ")
            .forEach { (name, text) -> TopicGroup.entries.forEach { assertFalse("$it $name", names(it, name, text)) } }
    }

    @Test
    fun onlyUnknownMutesAreReadAndAFailureStopsTheRest() = runBlocking {
        CommunityTopics.record(listOf("known" to "Known | text"))
        val asked = mutableListOf<List<String>>()
        val muted = listOf("Known") + (1..45).map { "muted$it" }
        readMutedCommunityTexts("account", muted, reader { names ->
            asked += names
            if (asked.size == 2) null else names.associateWith { CommunityTopics.Known("$it | anime") }
        })
        assertEquals(listOf(20, 20), asked.map { it.size })
        assertFalse("Known" in asked.flatten())
        assertNotNull(CommunityTopics.text("muted1"))
        assertNull(CommunityTopics.text("muted21"))
    }

    /** REVIEW115_WHAT_WAS_READ_IS_KEPT_V1 */
    @Test
    fun everyTextReadIsThereAfterARestart() = runBlocking {
        val muted = (1..60).map { "muted$it" }
        readMutedCommunityTexts("account", muted, reader { names -> names.associateWith { CommunityTopics.Known("$it | anime") } })
        CommunityTopics.clear()
        assertEquals(emptyList<String>(), muted.filter { CommunityTopics.text(it) == null })
    }

    @Test
    fun whatWasReadIsKeptWhenThePageIsLeftAtThatMoment() = runBlocking {
        var page: Job? = null
        val answer = mapOf("muted" to CommunityTopics.Known("Muted"))
        page = launch(start = CoroutineStart.LAZY) {
            readMutedCommunityTexts("account", listOf("muted"), reader { page!!.cancel(); answer })
        }
        page.join()
        assertEquals("Muted", CommunityTopics.text("muted"))
    }

    /** REVIEW115_THE_LAST_WRITE_HAS_THE_NEWEST_TEXTS_V1: a feed's write is slow while the page saves. */
    @Test
    fun aSlowerWriteDoesNotPutAnOlderCopyOverTheLastOne() {
        CommunityTopics.ensureLoaded()
        val writing = CountDownLatch(1)
        val release = CountDownLatch(1)
        val first = AtomicBoolean(true)
        CommunityTopics.store = {
            if (first.getAndSet(false)) {
                writing.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
            preferences
        }
        val feed = Thread { CommunityTopics.record(listOf("fromthefeed" to "Feed")) }.apply { start() }
        assertTrue(writing.await(5, TimeUnit.SECONDS))
        CommunityTopics.record(listOf("muted" to "Muted"))
        val page = Thread { CommunityTopics.saveNow() }.apply { start(); join(300) }
        release.countDown()
        feed.join(5_000)
        page.join(5_000)
        CommunityTopics.clear()
        assertEquals("Feed", CommunityTopics.text("fromthefeed"))
        assertEquals("Muted", CommunityTopics.text("muted"))
    }

    @Test
    fun aRefusedCommunityIsAnsweredAndAServerErrorStops() = runBlocking {
        val asked = Collections.synchronizedList(mutableListOf<String>())
        val client = client(asked) { name -> when (name) { "gone" -> 404; "moved" -> 302; else -> 200 } }
        val texts = readCommunityTexts(client, listOf("Naruto", "gone", "moved"), rateLimitIsLow = { false })
        assertEquals(CommunityTopics.Known("Title | About it", over18 = true), texts["Naruto"])
        assertEquals(CommunityTopics.Known(""), texts["gone"])
        assertEquals("a redirect", CommunityTopics.Known(""), texts["moved"])

        asked.clear()
        val failing = readCommunityTexts(client(asked) { 500 }, (1..20).map { "c$it" }, rateLimitIsLow = { false })
        assertTrue(failing.isEmpty())
        assertTrue("asked for ${asked.distinct().size}", asked.distinct().size <= 4)

        asked.clear()
        assertTrue(readCommunityTexts(client(asked) { 200 }, listOf("Naruto"), rateLimitIsLow = { true }).isEmpty())
        assertTrue(asked.isEmpty())
    }

    @Test
    fun theTopOfAllIsReadOnceAndOnlyWhileNoTopicIsSet() = runBlocking {
        var asked = 0
        var answer: Map<String, CommunityTopics.Known>? = null
        val reader = reader(seen = { asked += 1; answer }) { null }
        CommunityTopics.configure(setOf("anime"), emptySet(), emptySet())
        readTextsForAFirstSuggestion("account", reader)
        assertEquals("a topic brings the texts with the feed", 0, asked)
        CommunityTopics.configure(emptySet(), emptySet(), emptySet())
        readTextsForAFirstSuggestion("account", reader)
        answer = mapOf("anime" to CommunityTopics.Known("Anime"))
        readTextsForAFirstSuggestion("account", reader)
        readTextsForAFirstSuggestion("account", reader)
        assertEquals("again after a failure, then never", 2, asked)
        assertEquals("Anime", CommunityTopics.text("anime"))
    }

    @Test
    fun theTopOfAllBringsEachCommunitysText() = runBlocking {
        val asked = mutableListOf<String>()
        val listing = """{"kind":"Listing","data":{"after":"t3_2","children":[{"kind":"t3","data":{"subreddit":"anime",
            "sr_detail":{"title":"Anime","public_description":"About it","over18":false}}}]}}"""
        val client = SubshellHttpClient(
            callFactory = OkHttpClient.Builder().addInterceptor { chain ->
                asked += chain.request().url.toString()
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(if (asked.size == 2) 503 else 200).message("x")
                    .body(listing.toResponseBody("application/json; charset=utf-8".toMediaType())).build()
            }.build(),
            endpoint = NetworkEndpoint.https("https://oauth.reddit.com/"),
            json = SubshellNetworkJson.providerJson,
            userAgent = "subshell-test",
        )
        assertEquals(mapOf("anime" to CommunityTopics.Known("Anime | About it")), readTextsInAll(client))
        assertTrue(asked.first(), "/r/all/hot" in asked.first() && "sr_detail=true" in asked.first())
        assertTrue("after=t3_2" in asked[1])
    }

    private fun reader(
        seen: () -> Map<String, CommunityTopics.Known>? = { null },
        texts: (List<String>) -> Map<String, CommunityTopics.Known>?,
    ) = object : CommunityTextReader {
        override suspend fun texts(account: String, names: List<String>) = texts(names)
        override suspend fun seenInAll(account: String) = seen()
    }

    private fun client(asked: MutableList<String>, code: (String) -> Int) = SubshellHttpClient(
        callFactory = OkHttpClient.Builder().addInterceptor { chain ->
            val segments = chain.request().url.pathSegments
            assertEquals("about", segments.last())
            val name = segments[segments.size - 2]
            asked += name
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code(name)).message("x")
                .body(
                    """{"kind":"t5","data":{"title":"Title","public_description":"About it","over18":true}}"""
                        .toResponseBody("application/json; charset=utf-8".toMediaType()),
                ).build()
        }.build(),
        endpoint = NetworkEndpoint.https("https://oauth.reddit.com/"),
        json = SubshellNetworkJson.providerJson,
        userAgent = "subshell-test",
    )
}
