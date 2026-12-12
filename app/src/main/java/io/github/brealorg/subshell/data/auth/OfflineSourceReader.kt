package io.github.brealorg.subshell.data.auth

import io.github.brealorg.subshell.data.RedditFeedSort
import io.github.brealorg.subshell.data.RedditListingTimePeriod
import io.github.brealorg.subshell.data.RedditMainFeed
import io.github.brealorg.subshell.model.Post

/** One list of posts to save for offline reading: a main feed, a community or a custom feed. */
internal data class OfflineReadTarget(
    val mainFeed: RedditMainFeed? = null,
    val communityName: String? = null,
    val customFeedPath: String? = null,
    val sort: RedditFeedSort = RedditFeedSort.HOT,
    val timePeriod: RedditListingTimePeriod = RedditListingTimePeriod.ALL,
) {
    init {
        require(listOfNotNull(mainFeed, communityName, customFeedPath).size == 1) { "An offline source is one list" }
    }
}

internal data class OfflineSourcePage(val posts: List<Post>, val nextCursor: String?)

/**
 * OFFLINENIGHT02_A_SAVE_NEVER_TOUCHES_THE_READERS_FEED_V1: one page of a source with the active
 * account's own token. Only the posts are handed back: the stored feeds the reader scrolls are
 * written by [AuthenticatedRedditFeedUpdater] and [CustomFeedReader], never from here.
 *
 * Null when this account cannot read now (not active, another grant); a read that reached for
 * Reddit and failed throws [CommunityReadFailure].
 */
internal fun interface OfflineSourceReader {
    suspend fun page(accountStableId: String, target: OfflineReadTarget, after: String?, limit: Int): OfflineSourcePage?
}
