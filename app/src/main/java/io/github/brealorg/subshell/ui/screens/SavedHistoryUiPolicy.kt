package io.github.brealorg.subshell.ui.screens

import io.github.brealorg.subshell.data.account.RedditSavedHistoryUiItem
import io.github.brealorg.subshell.model.Comment
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.ProfileCommentFixture
import io.github.brealorg.subshell.model.ThreadPlacement

internal data class SavedCommentNavigationTarget(
    val postId: String,
    val commentId: String,
)

internal fun savedHistoryItemKey(
    prefix: String,
    item: RedditSavedHistoryUiItem,
): String = "$prefix-${item.fullname}"

internal fun savedHistoryMediaPosts(
    items: List<RedditSavedHistoryUiItem>,
): List<Post> = items.mapNotNull { item ->
    (item as? RedditSavedHistoryUiItem.PostItem)?.post
}

internal fun RedditSavedHistoryUiItem.savedCommentNavigationTarget():
    SavedCommentNavigationTarget? =
    (this as? RedditSavedHistoryUiItem.CommentItem)?.comment?.let { comment ->
        SavedCommentNavigationTarget(
            postId = comment.postId,
            commentId = comment.id,
        )
    }

/** A saved comment without the thread around it, for the save and unsave of its row. */
internal fun ProfileCommentFixture.asUnthreadedComment(saved: Boolean): Comment = Comment(
    id = id, author = author, age = age, body = body, score = score, depth = 0, accent = 0L, saved = saved,
)

/** [comment] of [post]'s open thread as Saved lists it. */
internal fun savedCommentItem(comment: Comment, post: Post): RedditSavedHistoryUiItem.CommentItem {
    val fullname = "t1_" + comment.id.trim().removePrefix("t1_")
    return RedditSavedHistoryUiItem.CommentItem(
        fullname = fullname,
        comment = ProfileCommentFixture(
            id = fullname,
            author = comment.author,
            postId = post.id.removePrefix("t3_"),
            age = comment.age,
            body = comment.body,
            score = comment.score,
            placement = ThreadPlacement.TOP,
            community = post.community,
            postTitle = post.title,
        ),
        nsfw = post.nsfw,
    )
}
