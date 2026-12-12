package io.github.brealorg.subshell.ui.screens

import io.github.brealorg.subshell.data.account.RedditSavedHistoryUiItem
import io.github.brealorg.subshell.data.account.SavedLibraryFilter
import io.github.brealorg.subshell.data.account.SavedLibraryKind
import io.github.brealorg.subshell.data.account.SavedLibraryUiEntry
import io.github.brealorg.subshell.data.account.SavedLibraryUiFolder
import io.github.brealorg.subshell.data.account.SavedLibraryUiState
import io.github.brealorg.subshell.data.account.savedCommunity
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import io.github.brealorg.subshell.model.ProfileCommentFixture
import io.github.brealorg.subshell.model.ThreadPlacement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** SAVEDLIBRARY01: which rows the Saved page shows, and what it counts. */
class SavedLibrary01ViewTest {
    private fun post(id: String, title: String = id, body: String = "", community: String = "kotlin") =
        RedditSavedHistoryUiItem.PostItem(
            "t3_$id",
            Post(
                id = "t3_$id", community = community, author = "someone", age = "1h", title = title, body = body,
                score = 1, comments = 0, kind = PostKind.TEXT, saved = true,
            ),
        )

    private fun comment(id: String, body: String, title: String) = RedditSavedHistoryUiItem.CommentItem(
        "t1_$id",
        ProfileCommentFixture(
            id = "t1_$id", author = "someone", postId = "p", age = "1h", body = body, score = 1,
            placement = ThreadPlacement.TOP, community = "Cooking", postTitle = title,
        ),
    )

    private fun library(vararg items: RedditSavedHistoryUiItem, inFolder: Set<String> = emptySet()) = SavedLibraryUiState(
        entries = items.map { SavedLibraryUiEntry(it, folderIds = if (it.fullname in inFolder) setOf("f") else emptySet()) },
        folders = listOf(SavedLibraryUiFolder("f", "Recipes")),
        complete = true,
    )

    private fun SavedLibraryView.names() = items.map { it.fullname }

    @Test
    fun redditsPagesComeFirstAndTheRestWhenTheyHaveEnded() {
        val library = library(post("new"), post("a"), post("kept"), post("b"), post("old"))
        fun view(ended: Boolean) =
            savedLibraryView(library, listOf(post("a"), post("b")), ended, SavedLibraryFilter()) { true }
        // A save made since the list was read is at the top; the rest waits for the list to end.
        assertEquals(listOf("t3_new", "t3_a", "t3_b"), view(ended = false).names())
        assertEquals(listOf("t3_new", "t3_a", "t3_b", "t3_kept", "t3_old"), view(ended = true).names())
    }

    @Test
    fun anItemJustUnsavedStaysWhereItIsUntilTheListIsReadAgain() {
        val view = savedLibraryView(library(post("b"), post("c")), listOf(post("a"), post("b")), false, SavedLibraryFilter()) { true }
        assertEquals(listOf("t3_a", "t3_b"), view.names())
    }

    @Test
    fun searchFindsEveryWordInAnyOfTheFields() {
        val library = library(
            post("a", title = "Weeknight RAMEN", body = "with noodles"),
            post("b", title = "Moon landing"),
            comment("c1", body = "Boil the noodles", title = "Ramen at home"),
            inFolder = setOf("t3_a"),
        )
        fun found(filter: SavedLibraryFilter) = savedLibraryView(library, emptyList(), false, filter) { true }.names()
        assertEquals(listOf("t3_a", "t1_c1"), found(SavedLibraryFilter(query = "noodles ramen")))
        assertEquals(listOf("t1_c1"), found(SavedLibraryFilter(query = "ramen", kind = SavedLibraryKind.COMMENTS)))
        assertEquals(listOf("t3_a"), found(SavedLibraryFilter(query = "ramen", folderId = "f")))
        assertEquals(listOf("t1_c1"), found(SavedLibraryFilter(community = "COOKING")))
    }

    // SAVEDLIBRARY01_SAVED_FOLLOWS_HIDDEN_COMMUNITIES_V1
    @Test
    fun whatIsHiddenIsNeitherFoundNorCounted() {
        val library = library(post("a", community = "kotlin"), post("secret", community = "hush"), inFolder = setOf("t3_a", "t3_secret"))
        fun view(filter: SavedLibraryFilter, paged: List<RedditSavedHistoryUiItem> = listOf(post("secret", community = "hush"))) =
            savedLibraryView(library, paged, true, filter) { it.savedCommunity != "hush" }
        val all = view(SavedLibraryFilter())
        assertEquals(listOf("t3_a"), all.names())
        assertEquals(1, all.total)
        assertEquals(mapOf("f" to 1), all.folderSizes)
        assertEquals(listOf("kotlin" to 1), all.communities)
        assertTrue(view(SavedLibraryFilter(query = "secret")).items.isEmpty())
    }

    @Test
    fun aDeletedFolderNoLongerNarrowsAndWithoutALibraryTheListIsReddits() {
        val view = savedLibraryView(library(post("a")), listOf(post("a")), true, SavedLibraryFilter(folderId = "gone")) { true }
        assertNull(view.filter.folderId)
        assertEquals(listOf("t3_a"), view.names())
        val without = savedLibraryView(null, listOf(post("a")), true, SavedLibraryFilter(query = "zzz")) { true }
        assertEquals(listOf("t3_a"), without.names())
        assertFalse(without.searchShown)
    }
}
