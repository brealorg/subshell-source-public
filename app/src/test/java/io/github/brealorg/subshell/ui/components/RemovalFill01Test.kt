package io.github.brealorg.subshell.ui.components

import io.github.brealorg.subshell.data.account.ModeratorReportTarget
import io.github.brealorg.subshell.data.account.RedditModeratorQueueKind
import io.github.brealorg.subshell.data.account.RedditRemovalReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** REMOVALFILL01_A_REASONS_PLACEHOLDERS_ARE_FILLED_IN_THE_MESSAGE_V1 */
class RemovalFill01Test {
    private val values = RemovalPlaceholderValues(
        author = "someone",
        kind = RedditModeratorQueueKind.POST,
        community = "subshell",
        postTitle = "A post",
        link = "https://www.reddit.com/comments/abc123/",
    )

    @Test
    fun bothBraceFormsAreFilled() {
        assertEquals(
            "Hi, someone. Your post titled [A post](https://www.reddit.com/comments/abc123/) left r/subshell.",
            fillRemovalPlaceholders(
                "Hi, {{author}}. Your {content_type} titled [{content_title}]({content_link}) left r/{{ subreddit }}.",
                values,
            ),
        )
        assertEquals(
            "someone post A post https://www.reddit.com/comments/abc123/",
            fillRemovalPlaceholders("{{USERNAME}} {kind} {{title}} {permalink}", values),
        )
    }

    @Test
    fun anUnknownNameOrAMissingValueStaysAsWritten() {
        assertEquals(
            "{{mod}} {reason} {{title}} {{ body }} {not a placeholder}",
            fillRemovalPlaceholders(
                "{{mod}} {reason} {{title}} {{ body }} {not a placeholder}",
                values.copy(postTitle = null),
            ),
        )
    }

    @Test
    fun aCommentLinksToItselfAndNamesItsPost() {
        val target = ModeratorReportTarget(
            fullname = "t1_def456",
            communityName = "subshell",
            postFullname = "t3_abc123",
        )
        val filled = removalPlaceholderValues(target, ModeratorRemovalSubject(author = "u/someone", postTitle = " A post "))
        assertEquals("someone", filled.author)
        assertEquals(RedditModeratorQueueKind.COMMENT, filled.kind)
        assertEquals("subshell", filled.community)
        assertEquals("A post", filled.postTitle)
        assertEquals("https://www.reddit.com/comments/abc123/_/def456/", filled.link)
    }

    @Test
    fun aDeletedAuthorAndACommentWithoutItsPostGiveNoValue() {
        val filled = removalPlaceholderValues(
            ModeratorReportTarget(fullname = "t1_def456", communityName = "subshell"),
            ModeratorRemovalSubject(author = "[deleted]"),
        )
        assertNull(filled.author)
        assertNull(filled.link)
        assertNull(filled.postTitle)
        assertEquals("Hi {{author}}", fillRemovalPlaceholders("Hi {{author}}", filled))
    }

    @Test
    fun aReasonAndASavedResponseAreFilledWhenPutInTheMessage() {
        val draft = RemovalResponseDraft(placeholders = values)
        draft.prefillFrom(RedditRemovalReason(id = "r1", title = "Rule 1", message = "Hi {{author}}, your {kind} broke rule 1."))
        assertEquals("Hi someone, your post broke rule 1.", draft.body)

        draft.useTemplate("Thanks {{author}}, see {{url}}")
        assertEquals("Thanks someone, see https://www.reddit.com/comments/abc123/", draft.body)
    }

    @Test
    fun whatTheModeratorEditedIsNeverFilledAgain() {
        val draft = RemovalResponseDraft(placeholders = values)
        draft.edit("I keep {{author}} as text")
        draft.prefillFrom(RedditRemovalReason(id = "r1", title = "Rule 1", message = "Hi {{author}}"))
        assertEquals("I keep {{author}} as text", draft.body)
    }
}
