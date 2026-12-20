package io.github.brealorg.subshell.topics

import android.content.SharedPreferences
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.ui.communityTopicMatch
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * TOPICSUGGEST01_WORD_GROUPS_ARE_MEASURED_V1 (owner 2026-12-19: "the app itself should suggest
 * such words"): words that belong together, offered as topics. Nothing is hidden by a group until
 * the reader adds it. Measured on 2 959 posts in All and Popular (1 253 communities, labelled by
 * hand; reports/2026-12-19-topic-suggestions.md). Words for countries and politics are left out:
 * their wrong hits were many (#318).
 *
 * A new word is measured first. Words with an everyday meaning ("overlord", "berserk") stay out,
 * and a word is matched as [communityTopicMatch] does.
 */
enum class TopicGroup(@param:StringRes val titleRes: Int, val words: List<String>) {
    ANIME(
        R.string.topic_group_anime,
        listOf(
            "anime", "manga", "manhwa", "manhua", "webtoon", "webtoons", "isekai", "light novel", "light novels",
            "otaku", "waifu", "hentai", "doujin", "shonen", "shounen", "shoujo", "seinen",
        ),
    ),

    // Communities about one series seldom say "anime": they were most of what ANIME missed.
    ANIME_SERIES(
        R.string.topic_group_anime_series,
        listOf(
            "naruto", "boruto", "one piece", "dragon ball", "jujutsu kaisen", "demon slayer", "kimetsu no yaiba",
            "attack on titan", "shingeki no kyojin", "my hero academia", "boku no hero", "chainsaw man",
            "spy x family", "hunter x hunter", "jojo's bizarre", "fullmetal alchemist", "tokyo ghoul",
            "tokyo revengers", "one punch man", "black clover", "solo leveling", "frieren", "evangelion", "gundam",
            "sailor moon", "re:zero", "sword art online", "konosuba", "mushoku tensei", "blue lock", "haikyuu",
            "dandadan", "oshi no ko", "vinland saga", "bocchi the rock", "fairy tail", "inuyasha", "studio ghibli",
            "code geass", "madoka magica", "nagatoro",
        ),
    ),
    GACHA(
        R.string.topic_group_gacha,
        listOf(
            "gacha", "hoyoverse", "genshin", "honkai", "zenless", "wuthering waves", "arknights", "blue archive",
            "azur lane", "punishing gray raven",
        ),
    ),
    VTUBER(R.string.topic_group_vtuber, listOf("vtuber", "vtubers", "hololive", "nijisanji")),
    FURRY(
        R.string.topic_group_furry,
        listOf("furry", "furries", "fursuit", "fursuits", "fursona", "anthro", "yiff"),
    ),
    ;

    /** Whether one of the reader's own [topics] says they want this group's subject hidden. */
    internal fun isAskedForBy(topics: Set<String>): Boolean =
        words.any { it in topics } || (this == ANIME_SERIES && ANIME.words.any { it in topics })
}

/**
 * What the reader answered to a group: the [words] offered then, and whether they wanted none of it.
 * TOPICSUGGEST02_NEW_WORDS_ARE_OFFERED_AGAIN_V1: words a later version adds to a group the reader
 * accepted are offered; a group they refused stays away until they ask for it.
 */
data class TopicAnswer(val words: Set<String>, val refused: Boolean)

/** A group to offer: the [words] not yet topics nor answered, and how many mutes speak for it. */
data class TopicSuggestion(
    val group: TopicGroup,
    val words: List<String>,
    val mutedMatches: Int,
)

/** TOPICSUGGEST01_THREE_MUTES_MAKE_A_PATTERN_V1: one or two mutes say nothing about a subject. */
internal const val TOPIC_SUGGESTION_MUTES = 3

/**
 * TOPICSUGGEST01_THE_MUTES_SUGGEST_THE_TOPIC_V1: the groups at least [TOPIC_SUGGESTION_MUTES] of the
 * [muted] communities are about, and those a topic of the reader's own belongs to ("anime" offers
 * "manga"). Compared on the device.
 */
internal fun topicSuggestions(
    topics: Set<String>,
    muted: Collection<String>,
    answered: Map<TopicGroup, TopicAnswer>,
    text: (String) -> String? = CommunityTopics::text,
): List<TopicSuggestion> = TopicGroup.entries.mapNotNull { group ->
    val answer = answered[group]
    if (answer?.refused == true) return@mapNotNull null
    val words = group.words.filterNot { it in topics || it in answer?.words.orEmpty() }
    if (words.isEmpty()) return@mapNotNull null
    val matches = muted.count { name -> communityTopicMatch(name, text(name), group.words) != null }
    if (matches < TOPIC_SUGGESTION_MUTES && answer == null && !group.isAskedForBy(topics)) return@mapNotNull null
    TopicSuggestion(group, words, matches)
}

/**
 * TOPICSUGGEST02_AN_ANSWER_CAN_BE_TAKEN_BACK_V1: how many groups would be offered with more than now
 * if the reader had not answered them.
 */
internal fun earlierTopicSuggestions(
    topics: Set<String>,
    muted: Collection<String>,
    answered: Map<TopicGroup, TopicAnswer>,
    text: (String) -> String? = CommunityTopics::text,
): Int {
    if (answered.isEmpty()) return 0
    return topicSuggestions(topics, muted, emptyMap(), text).count { it.group in answered }
}

/**
 * TOPICSUGGEST01_WHAT_A_SUGGESTION_WOULD_HIDE_IS_SHOWN_V1: the communities seen in Popular and All
 * that [words] would hide and that nothing hides already.
 */
internal fun topicSuggestionAlsoHides(
    words: Collection<String>,
    muted: Collection<String>,
    topics: Set<String>,
    exceptions: Set<String>,
    joined: Set<String>,
    showNsfw: Boolean,
): List<String> {
    if (words.isEmpty()) return emptyList()
    val spared = (muted + exceptions + joined).mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
    return CommunityTopics.knownEntries().filter { (name, entry) ->
        name !in spared &&
            (showNsfw || !entry.over18) &&
            communityTopicMatch(name, entry.text, words) != null &&
            (topics.isEmpty() || communityTopicMatch(name, entry.text, topics) == null)
    }.map { it.first }.sorted()
}

/**
 * TOPICSUGGEST01_AN_ANSWERED_SUGGESTION_STAYS_AWAY_V1: the groups the reader added or said no to,
 * and those a mute has offered once. Kept sealed on this device beside the communities' texts
 * (the "texts." prefix is what that file seals), never in a backup: the topics themselves are.
 */
object TopicSuggestionAnswers {
    private const val ANSWERED_KEY = "texts.suggestions-answers.v1"
    private const val OFFERED_KEY = "texts.suggestions-offered.v1"

    private val lock = Any()

    @Volatile
    private var loaded = false

    /** Observed by the Topics page. */
    var answered by mutableStateOf<Map<TopicGroup, TopicAnswer>>(emptyMap())
        private set

    @Volatile
    private var offered: Set<TopicGroup> = emptySet()

    /** Reads the stored answers now; the application calls it off the main thread at start. */
    fun ensureLoaded() {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            val stored = preferences()
            answered = readAnswers(stored) + answered
            offered = offered + readOffered(stored)
            loaded = true
        }
    }

    /** The reader added some of [group]'s words, or [refused] it. */
    fun answer(group: TopicGroup, refused: Boolean) =
        setAnswered { it + (group to TopicAnswer(group.words.toSet(), refused)) }

    /** Undo: [group] is as it was before its last answer ([previous]). */
    fun undo(group: TopicGroup, previous: TopicAnswer?) =
        setAnswered { if (previous == null) it - group else it + (group to previous) }

    /** TOPICSUGGEST02_AN_ANSWER_CAN_BE_TAKEN_BACK_V1: every group may be suggested again. */
    fun reopenAll() = setAnswered { emptyMap() }

    /** True the first time a mute may offer [group]; false from then on. */
    fun offerOnce(group: TopicGroup): Boolean {
        ensureLoaded()
        synchronized(lock) {
            if (group in offered || group in answered) return false
            offered = offered + group
            write(OFFERED_KEY, offered.map { it.name })
            return true
        }
    }

    private fun setAnswered(change: (Map<TopicGroup, TopicAnswer>) -> Map<TopicGroup, TopicAnswer>) {
        ensureLoaded()
        synchronized(lock) {
            answered = change(answered)
            write(
                ANSWERED_KEY,
                answered.map { (group, answer) ->
                    (listOf(group.name, if (answer.refused) REFUSED else ACCEPTED) + answer.words).joinToString("\t")
                },
            )
        }
    }

    /** For tests: forget what is in memory. */
    fun clear() = synchronized(lock) {
        answered = emptyMap()
        offered = emptySet()
        loaded = false
        readFirstTexts = false
    }

    private fun preferences(): SharedPreferences? = runCatching { CommunityTopics.store?.invoke() }.getOrNull()

    private fun lines(stored: SharedPreferences?, key: String): List<String> =
        runCatching { stored?.getString(key, null) }.getOrNull()?.lines().orEmpty()

    private fun readOffered(stored: SharedPreferences?): Set<TopicGroup> {
        val names = lines(stored, OFFERED_KEY)
        return TopicGroup.entries.filterTo(linkedSetOf()) { it.name in names }
    }

    private fun readAnswers(stored: SharedPreferences?): Map<TopicGroup, TopicAnswer> =
        lines(stored, ANSWERED_KEY).mapNotNull { line ->
            val fields = line.split('\t')
            val group = TopicGroup.entries.firstOrNull { it.name == fields[0] } ?: return@mapNotNull null
            group to TopicAnswer(fields.drop(2).toSet(), refused = fields.getOrNull(1) == REFUSED)
        }.toMap()

    private fun write(key: String, lines: List<String>) {
        preferences()?.edit()?.putString(key, lines.joinToString("\n"))?.apply()
    }

    private const val REFUSED = "no"
    private const val ACCEPTED = "yes"
}

/**
 * The group a new mute of [community] completes, offered once: the community is about it, so are
 * enough of the [muted] ones, and no topic of the reader's covers it yet.
 */
internal fun topicGroupToOfferAfterMute(
    community: String,
    topics: Set<String>,
    muted: Collection<String>,
): TopicSuggestion? {
    TopicSuggestionAnswers.ensureLoaded()
    return topicSuggestions(topics, muted, TopicSuggestionAnswers.answered).firstOrNull { suggestion ->
        suggestion.mutedMatches >= TOPIC_SUGGESTION_MUTES &&
            suggestion.group !in TopicSuggestionAnswers.answered &&
            !suggestion.group.isAskedForBy(topics) &&
            communityTopicMatch(community, CommunityTopics.text(community), suggestion.group.words) != null &&
            TopicSuggestionAnswers.offerOnce(suggestion.group)
    }
}

/** Reads what communities say about themselves, for an account; null when it could not ask. */
interface CommunityTextReader {
    suspend fun texts(account: String, names: List<String>): Map<String, CommunityTopics.Known>?

    /** The communities at the top of All now. */
    suspend fun seenInAll(account: String): Map<String, CommunityTopics.Known>?
}

private const val TEXTS_PER_READ = 20

/** A reader with more mutes than this gets suggestions from the first ones. */
private const val MAX_MUTED_TEXTS = 400

/**
 * TOPICSUGGEST01_MUTED_TEXTS_ARE_READ_ONCE_V1: a muted community is not seen in the feeds, so its
 * text is read from Reddit, only while the Topics page is open and only when not known yet. It
 * stops at the first read that could not ask; the names alone still suggest.
 */
internal suspend fun readMutedCommunityTexts(
    account: String,
    muted: Collection<String>,
    reader: CommunityTextReader,
) {
    val missing = muted.take(MAX_MUTED_TEXTS).filter { CommunityTopics.text(it) == null }
    try {
        for (names in missing.chunked(TEXTS_PER_READ)) {
            val texts = reader.texts(account, names) ?: return
            keep(texts)
            if (texts.size < names.size) return
        }
    } finally {
        // REVIEW115_THE_TOPICS_PAGE_DOES_NOT_WAIT_FOR_THE_SAVE_V1: also when the reader leaves the page in
        // the middle; sealing up to 1 000 texts does not belong on the main thread.
        withContext(NonCancellable + Dispatchers.IO) { CommunityTopics.saveNow() }
    }
}

/** What Reddit answered is kept, also when the page was left meanwhile. */
private suspend fun keep(texts: Map<String, CommunityTopics.Known>) =
    withContext(NonCancellable + Dispatchers.IO) { CommunityTopics.recordKnown(texts.toList()) }

/**
 * TOPICSUGGEST01_A_FIRST_SUGGESTION_SHOWS_WHAT_IT_WOULD_HIDE_V1: the feeds carry the communities'
 * texts only while a topic is set, so before the first one a suggestion had nothing to show. The
 * top of All is read once, while the Topics page is open and has something to suggest.
 */
internal suspend fun readTextsForAFirstSuggestion(account: String, reader: CommunityTextReader) {
    if (CommunityTopics.active || readFirstTexts) return
    val texts = reader.seenInAll(account) ?: return
    keep(texts)
    readFirstTexts = true
}

@Volatile
private var readFirstTexts = false
