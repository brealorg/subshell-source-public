package io.github.brealorg.subshell.ui

// FEEDFILTER01_ACCOUNTS_IN_ALL_AND_POPULAR_ARE_FILTERED_V1 (owner 2026-12-06, a reader's
// request; docs/feed-filter-investigation.md): in All and Popular, posts from accounts that
// look new or throwaway can be hidden. Off by default. Thresholds are the reader's; an
// account Subshell knows nothing about is shown.

/** The reader's account filter for All and Popular. Stored as one content-filter key. */
data class AccountFilter(
    val enabled: Boolean = false,
    /** Hide below this comment karma; 0 = no limit. */
    val minCommentKarma: Int = DEFAULT_MIN_COMMENT_KARMA,
    /** Hide accounts younger than this many days; 0 = no limit. */
    val minAccountAgeDays: Int = DEFAULT_MIN_ACCOUNT_AGE_DAYS,
    /** Hide above this post karma; 0 = no limit. */
    val maxPostKarma: Long = 0L,
    /**
     * Hide accounts with no comment anyone can see and under [NO_VISIBLE_COMMENTS_KARMA_LIMIT]
     * comment karma (one request per such author).
     */
    val noVisibleComments: Boolean = false,
    /**
     * FEEDFILTER03_COMMENTS_OUTSIDE_THE_LIMITS_ARE_FOLDED_V1: also fold comments from accounts
     * outside the limits, in every thread outside the reader's communities.
     */
    val inComments: Boolean = false,
) {
    fun encode(): String = listOf(
        if (enabled) "1" else "0",
        minCommentKarma.toString(),
        minAccountAgeDays.toString(),
        maxPostKarma.toString(),
        if (noVisibleComments) "1" else "0",
        if (inComments) "1" else "0",
    ).joinToString(";")

    /** Whether [facts] fall outside the reader's limits; null facts are never hidden. */
    fun hidesAuthor(facts: AuthorFacts?, nowEpochSeconds: Long): Boolean {
        if (!enabled || facts == null) return false
        if (minCommentKarma > 0 && facts.commentKarma < minCommentKarma) return true
        if (minAccountAgeDays > 0 && facts.createdEpochSeconds > 0L &&
            nowEpochSeconds - facts.createdEpochSeconds < minAccountAgeDays * SECONDS_PER_DAY
        ) {
            return true
        }
        if (maxPostKarma > 0L && facts.postKarma > maxPostKarma) return true
        // FEEDFILTER02_A_HIDDEN_PROFILE_COUNTS_ONLY_WITH_LITTLE_KARMA_V1 (measured 2026-12-06, 1 049
        // posts): about 47 % of authors in All and Popular show no comments, mostly ordinary
        // accounts (median 11k comment karma, 3 years); with under 1 000 it is about 8 %.
        return noVisibleComments && facts.noVisibleComments == true && facts.commentKarma < NO_VISIBLE_COMMENTS_KARMA_LIMIT
    }

    companion object {
        const val DEFAULT_MIN_COMMENT_KARMA = 10
        const val DEFAULT_MIN_ACCOUNT_AGE_DAYS = 30
        const val NO_VISIBLE_COMMENTS_KARMA_LIMIT = 1_000L
        val COMMENT_KARMA_OPTIONS = listOf(0, 10, 100, 1_000)
        val ACCOUNT_AGE_OPTIONS = listOf(0, 7, 30, 90, 365)
        val POST_KARMA_OPTIONS = listOf(0L, 100_000L, 1_000_000L, 10_000_000L)
        private const val SECONDS_PER_DAY = 86_400L

        /** Reads [encoded]; anything unreadable is the default, a field missing keeps its default. */
        fun decode(encoded: String?): AccountFilter {
            val parts = encoded.orEmpty().split(';')
            if (parts.size < 2) return AccountFilter()
            val defaults = AccountFilter()
            return AccountFilter(
                enabled = parts.getOrNull(0) == "1",
                minCommentKarma = parts.getOrNull(1)?.toIntOrNull()?.takeIf { it >= 0 } ?: defaults.minCommentKarma,
                minAccountAgeDays = parts.getOrNull(2)?.toIntOrNull()?.takeIf { it >= 0 } ?: defaults.minAccountAgeDays,
                maxPostKarma = parts.getOrNull(3)?.toLongOrNull()?.takeIf { it >= 0L } ?: defaults.maxPostKarma,
                noVisibleComments = parts.getOrNull(4) == "1",
                inComments = parts.getOrNull(5) == "1",
            )
        }
    }
}

/** What Reddit says about one author; [noVisibleComments] is null until it was checked. */
data class AuthorFacts(
    val commentKarma: Long,
    val postKarma: Long,
    val createdEpochSeconds: Long,
    val admin: Boolean = false,
    val noVisibleComments: Boolean? = null,
)
