package io.github.brealorg.subshell.ui.components

import io.github.brealorg.subshell.data.account.ModeratorReportTarget
import io.github.brealorg.subshell.data.account.RedditModeratorQueueKind
import io.github.brealorg.subshell.ui.redditWebUrl

/**
 * REMOVALFILL01_A_REASONS_PLACEHOLDERS_ARE_FILLED_IN_THE_MESSAGE_V1: Reddit sends
 * a removal message as it is written: on 2026-12-17 a reason holding
 * `{{author}}` and `{content_type}` reached the author with both as plain text
 * (Reddit adds only its own "removed because of" line, a greeting and the post
 * link). The app fills the placeholders it knows when a reason or a saved
 * response is put in the message, so the moderator sees the text that will be
 * sent and can still change it. Both `{{name}}` (AutoModerator's form) and
 * `{name}` are read; a name the app does not know, or one with no value for
 * this item, stays as written. SAVEDRESPONSES01: a Modmail reply and a ban
 * message fill a saved response the same way (author and subreddit; no post).
 */
internal data class RemovalPlaceholderValues(
    val author: String? = null,
    val kind: RedditModeratorQueueKind? = null,
    val community: String? = null,
    val postTitle: String? = null,
    val link: String? = null,
) {
    companion object {
        val NONE = RemovalPlaceholderValues()
    }
}

/** What a removal form knows about the item beside its target. */
internal data class ModeratorRemovalSubject(
    val author: String? = null,
    val postTitle: String? = null,
)

private val REMOVAL_PLACEHOLDER = Regex("""\{\{\s*([A-Za-z_]+)\s*\}\}|\{([A-Za-z_]+)\}""")

internal fun fillRemovalPlaceholders(text: String, values: RemovalPlaceholderValues): String =
    REMOVAL_PLACEHOLDER.replace(text) { match ->
        val name = (match.groups[1] ?: match.groups[2])?.value?.lowercase()
        name?.let { removalPlaceholderValue(it, values) } ?: match.value
    }

private fun removalPlaceholderValue(name: String, values: RemovalPlaceholderValues): String? = when (name) {
    "author", "username", "user" -> values.author
    "kind", "type", "content_type" -> when (values.kind) {
        RedditModeratorQueueKind.POST -> "post"
        RedditModeratorQueueKind.COMMENT -> "comment"
        null -> null
    }
    "subreddit", "community" -> values.community
    "title", "post_title", "content_title" -> values.postTitle
    "url", "link", "permalink", "content_link" -> values.link
    else -> null
}

/** The values one item gives its removal form. A deleted or unknown author gives none. */
internal fun removalPlaceholderValues(
    target: ModeratorReportTarget,
    subject: ModeratorRemovalSubject,
): RemovalPlaceholderValues {
    val comment = target.fullname.startsWith("t1_")
    val postId = target.postFullname?.removePrefix("t3_")
    val link = postId?.let { id ->
        if (comment) {
            redditWebUrl("/comments/$id/_/${target.fullname.removePrefix("t1_")}/")
        } else {
            redditWebUrl("/comments/$id/")
        }
    }
    return RemovalPlaceholderValues(
        author = placeholderAuthor(subject.author),
        kind = if (comment) RedditModeratorQueueKind.COMMENT else RedditModeratorQueueKind.POST,
        community = target.communityName,
        postTitle = subject.postTitle?.trim()?.takeIf { it.isNotEmpty() },
        link = link,
    )
}

/** A name as `{{author}}` gives it: without u/, none for a deleted or unknown author. */
internal fun placeholderAuthor(raw: String?): String? =
    raw?.trim()?.removePrefix("u/")?.removePrefix("/u/")?.trim()
        ?.takeIf { it.isNotEmpty() && it != "[deleted]" }
