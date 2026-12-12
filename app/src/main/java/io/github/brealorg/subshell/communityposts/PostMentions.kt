package io.github.brealorg.subshell.communityposts

import android.content.Context
import android.content.SharedPreferences
import io.github.brealorg.subshell.data.auth.CommunityReadFailure
import io.github.brealorg.subshell.data.auth.PostMentionSearchPage
import io.github.brealorg.subshell.data.error.FailureDetails
import io.github.brealorg.subshell.data.privateprefs.SealedKeysPreferences
import io.github.brealorg.subshell.inbox.backgroundSyncFailureDetails
import io.github.brealorg.subshell.inbox.isTransientNetworkFailure
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.ui.ContentFilterType
import io.github.brealorg.subshell.ui.ContentFilters
import kotlin.coroutines.cancellation.CancellationException

/**
 * POSTMENTION01_A_POST_THAT_NAMES_YOU_IS_FOUND_V1 (owner 2026-11-30): Reddit puts u/name in a
 * comment into the inbox (/message/mentions), but u/name in a post's own text reaches only
 * Reddit's app (checked on reddit.com's username mentions: a post naming u/brealorg was not
 * there). Reddit's post search reads post text, so the account's name is searched (New) and a
 * post is kept when its title or text names the account as u/name or /u/name. Its own posts never.
 */
internal fun postMentionsOf(posts: List<Post>, username: String): List<Post> {
    val name = username.trim().removePrefix("/").removePrefix("u/").trim()
    if (name.isEmpty()) return emptyList()
    val mention = userMention(name)
    return posts.filter { post ->
        !post.author.trim().removePrefix("u/").equals(name, ignoreCase = true) &&
            (mention.containsMatchIn(unescapedMarkdown(post.title)) || mention.containsMatchIn(unescapedMarkdown(post.body)))
    }
}

private fun userMention(name: String): Regex = Regex(
    "(?<![A-Za-z0-9_/-])/?u/" + Regex.escape(name) + "(?![A-Za-z0-9_-])",
    RegexOption.IGNORE_CASE,
)

/** Whether [text] names [username] as u/name or /u/name. */
internal fun textNamesUser(text: String, username: String): Boolean {
    val name = username.trim().removePrefix("/").removePrefix("u/").trim()
    return name.isNotEmpty() && userMention(name).containsMatchIn(unescapedMarkdown(text))
}

/**
 * POSTMENTION02_AN_ESCAPED_NAME_IS_STILL_A_NAME_V1: Reddit's rich-text editor writes u/subshell\_dev
 * into the post's markdown; a backslash before a markdown character is dropped before matching.
 */
internal fun unescapedMarkdown(text: String): String = MARKDOWN_ESCAPE.replace(text, "$1")

private val MARKDOWN_ESCAPE = Regex("""\\([\\`*_{}\[\]()#+\-.!|~>^])""")

/**
 * POSTMENTION01_SEEN_MENTIONS_ARE_KEPT_BY_ID_V1: search is not a timeline (a post can be indexed
 * after a newer one), so what was seen is a set of post ids, not a newest-id watermark: the newest
 * [MAX_SEEN] by id, per account, sealed beside what the community check saw ("seen." is sealed),
 * device-local and never in a backup. A post older than all of them while the set is full is old.
 */
internal class PostMentionSeenStore(
    private val preferences: SharedPreferences,
) {
    constructor(context: Context) : this(
        SealedKeysPreferences.named(context.applicationContext, COMMUNITY_POST_SEEN_PREFERENCES),
    )

    /** The ids seen, or null for a new baseline (never checked, or not for [BASELINE_MAX_AGE_MILLIS]). */
    fun seen(accountStableId: String, nowEpochMillis: Long): Set<String>? {
        val text = runCatching { preferences.getString(key(accountStableId), null) }.getOrNull() ?: return null
        val lines = text.lines()
        val checkedAt = lines.firstOrNull()?.toLongOrNull() ?: return null
        if (nowEpochMillis - checkedAt > COMMUNITY_POST_BASELINE_MAX_AGE_MILLIS) return null
        return lines.drop(1).firstOrNull().orEmpty().split(',').filter(String::isNotBlank).toSet()
    }

    fun save(accountStableId: String, ids: Collection<String>, nowEpochMillis: Long) {
        val kept = ids.map(::bareId).filter(String::isNotEmpty).distinct()
            .sortedByDescending { redditPostOrdinal(it) ?: Long.MIN_VALUE }
            .take(MAX_SEEN)
        preferences.edit().putString(key(accountStableId), "$nowEpochMillis\n" + kept.joinToString(",")).apply()
    }

    fun forgetAccount(accountStableId: String) {
        preferences.edit().remove(key(accountStableId)).apply()
    }

    private fun key(accountStableId: String) = MENTIONS_SEEN_KEY_PREFIX + communityAccountKey(accountStableId)

    companion object {
        const val MAX_SEEN = 200
    }
}

/** The outcome of one search for posts naming the account. */
internal data class PostMentionCheckRun(val found: Int, val posted: Int, val transientNetworkFailure: Boolean)

/**
 * POSTMENTION01_A_POST_THAT_NAMES_YOU_IS_FOUND_V1: the first run (or one after a week without a
 * check) only learns what is there; afterwards each new post naming the account is kept for Inbox ›
 * Activity and, while [notifyEnabled], notified.
 *
 * POSTMENTION02 (review of POSTMENTION01, 2026-11-30):
 * - THE_SEARCH_PAGES_UNTIL_IT_MEETS_WHAT_WAS_SEEN_V1: a page whose every post is new is followed
 *   by the next one (at most [POST_MENTION_MAX_PAGES]), so a busy name does not push a mention
 *   past one page between two checks.
 * - BLOCKED_AND_FILTERED_AUTHORS_NAME_NOBODY_V1: Reddit keeps mentions by people the reader
 *   blocked out of the inbox; posts by a blocked or filtered (Content filters › Users) author
 *   are neither kept nor notified. [hiddenAuthor] is read only when something new was found.
 * - A_CHECK_NOTIFIES_AT_MOST_FIVE_V1: as the community check; Activity keeps them all.
 *
 * POSTMENTION03 (review of POSTMENTION02, 2026-11-30):
 * - A_MENTION_IS_ANNOUNCED_BY_THE_MENTION_CHECK_V1: a post that names the reader is the mention
 *   check's to notify; the community check leaves it alone while this check runs with the type on
 *   (`communityCheckLeavesMentions`), so one post is notified once and never by neither.
 * - THE_SEARCH_PAGES_ONLY_WHILE_IT_FINDS_NEW_MENTIONS_V1: a page is followed by the next only
 *   while it brings new mentions and none seen before (raw hits were compared, and an account
 *   never named read four pages every run).
 * - A_LATER_PAGE_THAT_FAILS_KEEPS_THE_EARLIER_ONES_V1.
 * - SCOPED_USER_FILTERS_COUNT_TOO_V1: [hiddenAuthor] sees the post (its community).
 * - WHAT_WAS_SEEN_IS_SAVED_BEFORE_THE_NOTIFICATION_V1: a store that cannot be written never
 *   notifies the same posts again every run.
 */
internal suspend fun runPostMentionCheck(
    accountStableId: String,
    username: String,
    load: suspend (after: String?) -> PostMentionSearchPage?,
    seenStore: PostMentionSeenStore,
    mutedNames: Set<String>,
    nowEpochMillis: Long,
    recordFailure: (FailureDetails) -> Unit,
    record: (List<CommunityActivityEntry>) -> Unit,
    notify: suspend (List<Post>) -> Int,
    notifyEnabled: Boolean = true,
    hiddenAuthor: suspend () -> (Post) -> Boolean = { { false } },
): PostMentionCheckRun {
    val seen = seenStore.seen(accountStableId, nowEpochMillis)
    val posts = mutableListOf<Post>()
    var after: String? = null
    var pages = 0
    var transient = false
    while (true) {
        val page = try {
            load(after)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val details = (failure as? CommunityReadFailure)?.details ?: backgroundSyncFailureDetails(failure)
            recordFailure(details)
            if (pages == 0) {
                return PostMentionCheckRun(found = 0, posted = 0, transientNetworkFailure = details.isTransientNetworkFailure())
            }
            transient = details.isTransientNetworkFailure()
            null
        }
        if (page == null) {
            if (pages == 0) return PostMentionCheckRun(0, 0, transient)
            break
        }
        posts += page.posts
        pages += 1
        val pageMentions = postMentionsOf(page.posts, username).map { bareId(it.id) }
        val onlyNewMentions = pageMentions.isNotEmpty() && pageMentions.none { it in seen.orEmpty() }
        after = page.after
        if (seen == null || !onlyNewMentions || after == null || pages >= POST_MENTION_MAX_PAGES) break
    }
    val mentions = postMentionsOf(posts, username)
    val ids = mentions.map { bareId(it.id) }
    if (seen == null) {
        seenStore.save(accountStableId, ids, nowEpochMillis)
        return PostMentionCheckRun(0, 0, transient)
    }
    val oldest = if (seen.size >= PostMentionSeenStore.MAX_SEEN) seen.mapNotNull(::redditPostOrdinal).minOrNull() else null
    val unseen = mentions.filter { post ->
        val id = bareId(post.id)
        id !in seen && (oldest == null || (redditPostOrdinal(id) ?: Long.MAX_VALUE) > oldest)
    }
    val hides = if (unseen.isEmpty()) { _: Post -> false } else hiddenAuthor()
    val new = unseen.filterNot(hides)
    if (new.isNotEmpty()) {
        record(new.map { it.postMentionActivityEntry(nowEpochMillis) })
    }
    seenStore.save(accountStableId, seen + ids, nowEpochMillis)
    val notified = if (!notifyEnabled) {
        emptyList()
    } else {
        new
            .filterNot { post -> mutedNames.any { it.equals(post.community.removePrefix("r/"), ignoreCase = true) } }
            .take(MAX_NOTIFIED_POSTS_PER_COMMUNITY)
    }
    val posted = if (notified.isEmpty()) 0 else notify(notified)
    return PostMentionCheckRun(found = new.size, posted = posted, transientNetworkFailure = transient)
}

/**
 * POSTMENTION02_BLOCKED_AND_FILTERED_AUTHORS_NAME_NOBODY_V1 + POSTMENTION03_SCOPED_USER_FILTERS_COUNT_TOO_V1:
 * a post is left out when its author is [blocked] or filtered in Content filters › Users, for every
 * community or for the post's own (the reader's other filter kinds do not apply to a mention).
 */
internal fun mentionAuthorHidden(filters: ContentFilters, blocked: Set<String>): (Post) -> Boolean {
    val userFilters = ContentFilters(
        users = filters.users,
        scoped = filters.scoped.filterTo(hashSetOf()) { it.type == ContentFilterType.USER },
    )
    val blockedNames = blocked.mapTo(hashSetOf()) { it.trim().removePrefix("u/").lowercase() }
    return { post -> post.author.trim().removePrefix("u/").lowercase() in blockedNames || userFilters.hides(post) }
}

/**
 * POSTMENTION03_A_MENTION_IS_ANNOUNCED_BY_THE_MENTION_CHECK_V1: the new posts the community check
 * notifies itself; one naming [username] is left to the mention check while it runs and notifies
 * ([mentionCheckNotifies]: Inbox notifications and the mention type both on).
 */
internal fun communityCheckLeavesMentions(posts: List<Post>, username: String?, mentionCheckNotifies: Boolean): List<Post> {
    if (!mentionCheckNotifies || username.isNullOrBlank()) return posts
    val named = postMentionsOf(posts, username).mapTo(hashSetOf()) { it.id }
    return posts.filterNot { it.id in named }
}


/** POSTMENTION01: a post naming the account, as Activity keeps it (its own id space: "mention:"). */
internal fun Post.postMentionActivityEntry(foundAtEpochMillis: Long): CommunityActivityEntry {
    val bare = bareId(id)
    return CommunityActivityEntry(
        stream = CommunityStream.MENTIONS,
        community = community.removePrefix("r/"),
        thingId = POST_MENTION_THING_PREFIX + bare,
        postId = bare,
        title = title,
        author = author,
        permalink = permalink,
        nsfw = nsfw,
        foundAtEpochMillis = foundAtEpochMillis,
    )
}

private fun bareId(id: String): String = id.trim().removePrefix("t3_").lowercase()

/** Activity ids of mentions differ from the same post found as a watched community's new post. */
internal const val POST_MENTION_THING_PREFIX = "mention:"

/** POSTMENTION02: pages of the search one check may read. */
internal const val POST_MENTION_MAX_PAGES = 4

/** Sealed with the rest of the file's "seen." keys. */
internal const val MENTIONS_SEEN_KEY_PREFIX = "seen.mentions."
