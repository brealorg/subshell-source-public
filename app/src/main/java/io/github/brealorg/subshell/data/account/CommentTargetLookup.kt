package io.github.brealorg.subshell.data.account

import io.github.brealorg.subshell.model.Post

/**
 * REFINE05_AN_UNREADABLE_COMMENT_POST_IS_TOLD_APART_FROM_A_FAILED_READ_V1 (review 2026-12-21): the
 * post behind a profile or saved comment. A null post used to mean every outcome, so a reader with
 * no connection was told the post could not be opened.
 */
sealed interface CommentTargetLookup {
    data class Found(val post: Post) : CommentTargetLookup

    /** The post cannot be opened: Reddit has none (or none this account may read), or the tap could not be read at all. */
    data object NotFound : CommentTargetLookup

    /** The read failed (the history's own notice says why) or its history moved on during it (nothing to say). */
    data object Failed : CommentTargetLookup
}
