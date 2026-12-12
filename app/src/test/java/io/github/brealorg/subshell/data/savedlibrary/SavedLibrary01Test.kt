package io.github.brealorg.subshell.data.savedlibrary

import io.github.brealorg.subshell.data.network.reddit.RedditSavedHistoryItem
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import io.github.brealorg.subshell.model.ProfileCommentFixture
import io.github.brealorg.subshell.model.ThreadPlacement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** SAVEDLIBRARY01_*: what stays, what goes and in which order (owner 2026-12-10). */
class SavedLibrary01Test {
    private fun names(library: SavedLibrary) = library.entries.map { it.fullname.removePrefix("t3_") }

    private fun library(vararg ids: String) = SavedLibrary(entries = ids.map { SavedLibraryEntry(savedPost(it)) })

    private fun SavedLibrary.filed(id: String) =
        (if (folder("f") == null) withNewFolder("f", "Recipes")!! else this).withInFolder("t3_$id", "f", true)

    @Test
    fun aPageAddsNewItemsWhereItBroughtThemAndLeavesTheRest() {
        val read = library("a", "b", "c", "d").withPage(listOf(savedPost("new"), savedPost("a"), savedPost("x"), savedPost("b")), after = null)
        assertEquals(listOf("new", "a", "x", "b", "c", "d"), names(read))
        assertEquals(listOf("a", "b", "y", "c"), names(library("a", "b", "c").withPage(listOf(savedPost("y")), after = "t3_b")))
        // The item the page came after is gone: at the end, not at the top.
        assertEquals(listOf("a", "b", "y"), names(library("a", "b").withPage(listOf(savedPost("y")), after = "t3_gone")))
    }

    @Test
    fun readingAnItemAgainKeepsItsFolders() {
        val read = library("a").filed("a").withPage(listOf(savedPost("a", title = "New title")), after = null)
        assertEquals(setOf("f"), read.entries.single().folderIds)
        assertEquals("New title", (read.entries.single().item as RedditSavedHistoryItem.PostItem).post.title)
    }

    // SAVEDLIBRARY01_A_MISSING_ITEM_IS_NOT_PROOF_V1
    @Test
    fun onlyWhatRedditSaysIsUnsavedGoesAndNotFromAFolder() {
        val start = library("a", "b", "c", "d", "e", "g", "h").filed("c")
        val listed = listOf(savedPost("a"), savedPost("d"))
        assertEquals(listOf("t3_b", "t3_e", "t3_g", "t3_h"), start.toAskAbout(listed).map { it.fullname })
        val answers = mapOf(
            "t3_b" to SavedItemAnswer.UNSAVED,
            "t3_c" to SavedItemAnswer.UNSAVED,
            "t3_e" to SavedItemAnswer.SAVED,
            "t3_g" to SavedItemAnswer.DELETED,
        )
        val read = start.withWholeList(listed, 5L, answers)
        assertEquals(listOf("a", "c", "d", "e", "g", "h"), names(read))
        assertFalse(read.entry("t3_e")!!.listedByReddit)
        assertTrue(read.entry("t3_g")!!.deletedOnReddit)
        // No answer: as it was, and asked about next time. The others are not asked about again.
        assertTrue(read.entry("t3_h")!!.listedByReddit)
        assertEquals(listOf("t3_h"), read.toAskAbout(listed).map { it.fullname })
        assertFalse(read.entry("t3_c")!!.listedByReddit)
        assertEquals(5L, read.lastWalkEpochMillis)
        // Back in Reddit's list: listed again, still in its folder.
        val back = read.withWholeList(listOf(savedPost("a"), savedPost("c"), savedPost("d")), 6L).entry("t3_c")!!
        assertTrue(back.listedByReddit)
        assertEquals(setOf("f"), back.folderIds)
    }

    @Test
    fun whatIsPastTheEndOfALongListStays() {
        val known = (1..1_200).map { "p$it" }
        val listed = (known.take(1_000) - "p500").map { savedPost(it) }
        val read = library(*known.toTypedArray()).withWholeList(listed, 5L, mapOf("t3_p500" to SavedItemAnswer.UNSAVED))
        assertEquals(1_199, read.entries.size)
        assertNull(read.entry("t3_p500"))
        assertEquals("p1200", names(read).last())
        assertTrue(read.entries.last().listedByReddit)
        // A long list that shares nothing with the library says nothing about what is in it.
        val others = (1..600).map { savedPost("q$it") }
        assertEquals(601, library("a").withWholeList(others, 5L).entries.size)
    }

    @Test
    fun anEmptyAnswerEmptiesNothing() {
        assertEquals(listOf("a"), names(library("a").withWholeList(emptyList(), 5L)))
        assertNull(library("a").withWholeList(emptyList(), 5L).lastWalkEpochMillis)
        assertEquals(5L, SavedLibrary().withWholeList(emptyList(), 5L).lastWalkEpochMillis)
    }

    @Test
    fun aNewSaveIsFirstAndUndoPutsAnItemBackWithItsFolders() {
        val start = library("a", "b", "c").filed("b")
        assertEquals(listOf("new", "a", "b", "c"), names(start.withSaved(savedPost("new"))))
        val removed = start.entry("t3_b")!!
        val without = start.without("t3_b")
        assertEquals(listOf("a", "c"), names(without))
        assertEquals(start, without.restoring(removed, 1))
        // Its folder was deleted meanwhile: saved again, in no folder.
        assertEquals(emptySet<String>(), without.withoutFolder("f").restoring(removed, 1).entry("t3_b")!!.folderIds)
    }

    // SAVEDLIBRARY01_A_DELETED_POSTS_TEXT_GOES_V1
    @Test
    fun aDeletedPostKeepsItsTitleAndFoldersOnly() {
        val post = savedPost("a", title = "Ramen", body = "The long recipe").let {
            RedditSavedHistoryItem.PostItem(it.post.copy(remoteImageUri = "https://i.redd.it/a.jpg", externalUrl = "https://example.org"))
        }
        val start = SavedLibrary(entries = listOf(SavedLibraryEntry(post))).filed("a")
        val told = start.withDeletedOnReddit("t3_a").entries.single()
        val shown = (told.item as RedditSavedHistoryItem.PostItem).post
        assertTrue(told.deletedOnReddit)
        assertEquals("Ramen", shown.title)
        assertEquals("", shown.body)
        assertNull(shown.remoteImageUri)
        assertNull(shown.externalUrl)
        assertEquals(setOf("f"), told.folderIds)

        // The same when Reddit's own list says so, also when it no longer gives the title.
        val listed = savedPost("a", title = "[deleted by user]", body = "[deleted]", author = "[deleted]")
        val read = start.withPage(listOf(listed), after = null).entries.single()
        assertTrue(read.deletedOnReddit)
        assertEquals("Ramen", (read.item as RedditSavedHistoryItem.PostItem).post.title)
        assertEquals("", read.item.post.body)
    }

    @Test
    fun aPostOfADeletedAccountKeepsItsText() {
        val read = library("a").withPage(listOf(savedPost("a", body = "Still here", author = "[deleted]")), after = null)
        assertFalse(read.entries.single().deletedOnReddit)
        assertEquals("Still here", (read.entries.single().item as RedditSavedHistoryItem.PostItem).post.body)
    }

    @Test
    fun foldersHaveOneNameEachAndGoWithoutTheirItems() {
        val start = library("a", "b").filed("a")
        assertNull(start.withNewFolder("g", "  recipes "))
        assertNull(start.withNewFolder("g", "   "))
        val two = start.withNewFolder("g", "Read   later")!!
        assertEquals("Read later", two.folder("g")!!.name)
        assertNull(two.withFolderNamed("g", "Recipes"))
        assertNotNull(two.withFolderNamed("f", "RECIPES"))
        val gone = two.withoutFolder("f")
        assertEquals(listOf("a", "b"), names(gone))
        assertEquals(emptySet<String>(), gone.entry("t3_a")!!.folderIds)
        assertEquals(gone, gone.withInFolder("t3_a", "f", true))
    }
}

internal fun savedPost(id: String, title: String = id, body: String = "", author: String = "someone") =
    RedditSavedHistoryItem.PostItem(
        Post(
            id = "t3_$id", community = "kotlin", author = author, age = "1h", title = title, body = body,
            score = 1, comments = 0, kind = PostKind.TEXT, saved = true,
        ),
    )

internal fun savedComment(id: String, body: String, title: String? = null, nsfw: Boolean = false) =
    RedditSavedHistoryItem.CommentItem(
        ProfileCommentFixture(
            id = "t1_$id", author = "someone", postId = "p", age = "1h", body = body, score = 1,
            placement = ThreadPlacement.TOP, community = "cooking", postTitle = title,
        ),
        nsfw = nsfw,
    )
