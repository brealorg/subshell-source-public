package io.github.brealorg.subshell.auth

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.account.PostSaveRequest
import io.github.brealorg.subshell.data.account.RedditCommentsUiState
import io.github.brealorg.subshell.data.account.RedditSavedHistoryUiItem
import io.github.brealorg.subshell.data.cache.CachePayloadSeal
import io.github.brealorg.subshell.data.savedlibrary.SavedLibraryDatabase
import io.github.brealorg.subshell.data.savedlibrary.SavedLibraryStore
import io.github.brealorg.subshell.data.savedlibrary.savedComment
import io.github.brealorg.subshell.data.savedlibrary.savedPost
import io.github.brealorg.subshell.data.savedlibrary.withWholeList
import io.github.brealorg.subshell.model.Comment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** SAVEDLIBRARY01_A_SETTLED_SAVE_REACHES_THE_LIBRARY_V1. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SavedLibrary01ControllerTest {
    private val me = "reddit:me"
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        SavedLibraryDatabase::class.java,
    ).allowMainThreadQueries().build()
    private val store = SavedLibraryStore({ database }, CachePayloadSeal.Plain, Dispatchers.Unconfined)
    private val job = Job()
    private val controller = SavedLibraryController(
        CoroutineScope(Dispatchers.Unconfined + job),
        store,
        mapDispatcher = Dispatchers.Unconfined,
        newFolderId = { "f" },
    )

    @After
    fun close() {
        job.cancel()
        database.close()
    }

    private val library get() = controller.uiState.value.getValue(me)
    private fun names() = library.entries.map { it.fullname }
    private fun start(vararg ids: String) = runBlocking { store.change(me) { it.withWholeList(ids.map { id -> savedPost(id) }, 1L) } }
    private fun item(id: String) = RedditSavedHistoryUiItem.PostItem("t3_$id", savedPost(id).post)

    private fun settle(fullname: String, saved: Boolean) = runBlocking {
        val request = PostSaveRequest(me, fullname, saved)
        controller.onSaveStarted(request)
        controller.onSaveSettled(request)
    }

    @Test
    fun undoBringsAnItemBackWithItsFoldersWhereItWas() {
        start("a", "b", "c")
        controller.createFolder(me, "Recipes") {}
        controller.setInFolder(me, item("b"), "f", true)

        settle("t3_b", saved = false)
        assertEquals(listOf("t3_a", "t3_c"), names())
        val change = controller.change.value!!
        assertFalse(change.saved)
        assertEquals("t3_b", change.item.fullname)
        controller.changeShown(change)

        settle("t3_b", saved = true)
        assertEquals(listOf("t3_a", "t3_b", "t3_c"), names())
        assertEquals(setOf("f"), library.entry("t3_b")!!.folderIds)
        // Back in its folder: there is nothing to ask.
        assertNull(controller.change.value)
    }

    @Test
    fun aSaveIsTheNewestAndOffersAFolderOnlyToAReaderWhoHasOne() {
        start("a")
        controller.noteItem(me, item("new"))
        settle("t3_new", saved = true)
        assertEquals(listOf("t3_new", "t3_a"), names())
        assertNull(controller.change.value)

        controller.createFolder(me, "Recipes") {}
        controller.noteItem(me, item("next"))
        settle("t3_next", saved = true)
        assertTrue(controller.change.value!!.saved)
    }

    @Test
    fun aSaveAnsweredAfterALogoutBringsNothingBack() = runBlocking {
        start("a")
        controller.noteItem(me, item("new"))
        val request = PostSaveRequest(me, "t3_new", true)
        controller.onSaveStarted(request)
        store.forgetAccount(me)
        controller.onSaveSettled(request)
        assertTrue(store.load(me).entries.isEmpty())
    }

    @Test
    fun anItemTheListHasNotBroughtYetCanGoInAFolder() {
        start("a")
        var made: String? = null
        controller.createFolder(me, "Recipes") { made = it }
        assertEquals("f", made)
        controller.createFolder(me, " recipes ") { made = it }
        assertNull(made)
        controller.setInFolder(me, item("late"), "f", true)
        assertEquals(setOf("f"), library.entry("t3_late")!!.folderIds)
    }

    // SAVEDLIBRARY01_A_DELETED_POSTS_TEXT_GOES_V1: a thread read from Reddit tells, its cached copy does not.
    @Test
    fun aSavedCommentFoundDeletedInItsThreadLosesItsText() {
        runBlocking { store.change(me) { it.withWholeList(listOf(savedComment("c1", "The secret sauce", "Ramen")), 1L) } }
        fun comment(id: String, author: String, body: String, children: List<Comment> = emptyList()) =
            Comment(id = id, author = author, age = "1h", body = body, score = 1, depth = 0, accent = 0L, children = children)
        val thread = RedditCommentsUiState(
            accountStableId = me,
            postId = "p",
            comments = listOf(comment("c0", "x", "Top", listOf(comment("c1", "[deleted]", "[deleted]")))),
        )
        controller.noteThread(thread.copy(fromCache = true))
        assertFalse(library.entries.single().deletedOnReddit)
        controller.noteThread(thread)
        val entry = library.entries.single()
        assertTrue(entry.deletedOnReddit)
        assertEquals("[deleted]", (entry.item as RedditSavedHistoryUiItem.CommentItem).comment.body)
        assertEquals("Ramen", entry.item.comment.postTitle)
    }
}
