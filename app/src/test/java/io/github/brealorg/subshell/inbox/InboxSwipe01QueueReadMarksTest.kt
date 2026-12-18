package io.github.brealorg.subshell.inbox

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.account.RedditModeratorQueueItem
import io.github.brealorg.subshell.data.account.RedditModeratorQueueKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * INBOXSWIPE01_A_QUEUE_ITEM_CAN_BE_MARKED_READ_V1: a queue item marked read leaves the count, a new
 * report makes it unread again, the marks outlive the process for their account only, and a
 * logout takes them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class InboxSwipe01QueueReadMarksTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val preferences = context.getSharedPreferences("inbox-swipe-01-test", Context.MODE_PRIVATE)
    private val accountA = "reddit:mod_a"
    private val accountB = "reddit:mod_b"

    private fun item(id: String, reports: Int = 0) = RedditModeratorQueueItem(
        fullname = "t3_$id",
        kind = RedditModeratorQueueKind.POST,
        communityName = "subshell",
        author = "someone",
        summary = "Post $id",
        reportCount = reports,
    )

    private fun marks() = ModQueueReadMarks(
        store = ModQueueReadStore(preferences),
        scope = CoroutineScope(Dispatchers.Unconfined),
        ioDispatcher = Dispatchers.Unconfined,
    )

    private fun ModQueueReadMarks.unread(account: String, items: List<RedditModeratorQueueItem>) =
        unreadQueueItems(items, marks.value[account].orEmpty())

    @Test
    fun aMarkedItemLeavesTheCountAndANewReportBringsItBack() {
        val marks = marks()
        marks.ensureLoaded(accountA)
        val queue = listOf(item("a"), item("b"))

        marks.setRead(accountA, listOf(queue[0]), read = true)
        assertEquals(listOf(queue[1]), marks.unread(accountA, queue))

        val reportedAgain = listOf(item("a", reports = 1), item("b"))
        assertEquals(reportedAgain, marks.unread(accountA, reportedAgain))
    }

    @Test
    fun unreadAgainCountsAgain() {
        val marks = marks()
        val queue = listOf(item("a"))
        marks.setRead(accountA, queue, read = true)
        marks.setRead(accountA, queue, read = false)
        assertEquals(queue, marks.unread(accountA, queue))
    }

    @Test
    fun theMarksOutliveTheProcessForTheirAccountOnly() {
        val queue = listOf(item("a"), item("b"))
        marks().setRead(accountA, queue, read = true)

        val next = marks()
        next.ensureLoaded(accountA)
        next.ensureLoaded(accountB)
        assertTrue(next.unread(accountA, queue).isEmpty())
        assertEquals(queue, next.unread(accountB, queue))
        assertEquals(setOf(accountA, accountB), next.loaded.value)
    }

    @Test
    fun aMarkBeforeTheStoredOnesAreReadKeepsThemAll() {
        val queue = listOf(item("a"), item("b"))
        marks().setRead(accountA, listOf(queue[0]), read = true)

        val next = marks()
        next.setRead(accountA, listOf(queue[1]), read = true)
        assertTrue(next.unread(accountA, queue).isEmpty())
        assertTrue(marks().also { it.ensureLoaded(accountA) }.unread(accountA, queue).isEmpty())
    }

    @Test
    fun aLogoutTakesTheMarks() {
        val queue = listOf(item("a"))
        val marks = marks()
        marks.setRead(accountA, queue, read = true)
        marks.queueSeen(accountA, queue)

        marks.forget(accountA)

        assertTrue(marks.queues.value[accountA] == null)
        val next = marks()
        next.ensureLoaded(accountA)
        assertEquals(queue, next.unread(accountA, queue))
    }
}
