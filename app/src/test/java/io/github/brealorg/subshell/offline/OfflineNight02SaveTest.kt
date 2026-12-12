package io.github.brealorg.subshell.offline

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.RedditCommentSort
import io.github.brealorg.subshell.data.RedditMainFeed
import io.github.brealorg.subshell.data.SampleData
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditCommentFailureKind
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditCommentLoader
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditCommentResult
import io.github.brealorg.subshell.data.auth.CommunityReadFailure
import io.github.brealorg.subshell.data.auth.OfflineSourcePage
import io.github.brealorg.subshell.data.auth.OfflineSourceReader
import io.github.brealorg.subshell.data.cache.RoomSubshellCacheStore
import io.github.brealorg.subshell.data.cache.SubshellCacheDatabase
import io.github.brealorg.subshell.data.error.FailureDetails
import io.github.brealorg.subshell.data.network.NetworkTransportFailureKind
import io.github.brealorg.subshell.model.Comment
import io.github.brealorg.subshell.model.GalleryItem
import io.github.brealorg.subshell.model.MediaFormat
import io.github.brealorg.subshell.model.Post
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** OFFLINENIGHT02/03: what one save reads, stores and leaves alone, over the real cache and files. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OfflineNight02SaveTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val directory: File = Files.createTempDirectory("offline-night").toFile()
    private val database = Room.inMemoryDatabaseBuilder(context, SubshellCacheDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private val cache = RoomSubshellCacheStore(database)
    private val images = OfflineImageStore(directory)
    private val copies = OfflineCopies(cache, images, imageTargetWidthPx = 0)
    private val home = OfflineSource(OfflineSourceKind.MAIN_FEED, RedditMainFeed.HOME.name)
    private var now = NIGHT

    @After
    fun close() {
        cache.close()
        directory.deleteRecursively()
    }

    private fun post(id: String, nsfw: Boolean = false, comments: Int = 3, picture: String = id) = SampleData.posts.first().copy(
        id = "t3_$id",
        nsfw = nsfw,
        comments = comments,
        remoteImageUri = "https://i.redd.it/$picture.png",
        gallery = listOf(
            GalleryItem(id = "g", label = "g", format = MediaFormat.IMAGE, remoteImageUri = "https://i.redd.it/$picture-g.png"),
        ),
    )

    private class Comments(private val answer: (String) -> AuthenticatedRedditCommentResult = { LOADED }) : AuthenticatedRedditCommentLoader {
        val read = mutableListOf<Pair<String, RedditCommentSort>>()
        override suspend fun cached(accountStableId: String, postId: String, sort: RedditCommentSort) = error("unused")
        override suspend fun synchronize(accountStableId: String, postId: String, sort: RedditCommentSort): AuthenticatedRedditCommentResult {
            read += postId to sort
            return answer(postId)
        }
        override suspend fun loadMore(accountStableId: String, postId: String, sort: RedditCommentSort, moreNodeId: String) = error("unused")
        override suspend fun cacheSubmittedComment(
            accountStableId: String,
            postId: String,
            sort: RedditCommentSort,
            parentFullname: String,
            comment: Comment,
        ) = error("unused")
    }

    private val checkpoints = mutableListOf<OfflinePending>()

    private suspend fun save(
        reader: OfflineSourceReader,
        comments: AuthenticatedRedditCommentLoader? = Comments(),
        account: String = ACCOUNT,
        postCount: Int = 50,
        includeNsfw: Boolean = true,
        resume: OfflinePending? = null,
        keep: OfflineKeep = OfflineKeep.WEEK,
        wanted: () -> Boolean = { true },
        active: () -> Boolean = { true },
        saveImage: suspend (String) -> Boolean = { uri -> images.write(uri, ByteArray(10)) },
    ) = saveOfflineSource(
        accountStableId = account,
        sourceKey = home.key,
        target = requireNotNull(home.readTarget()),
        postCount = postCount,
        keep = keep,
        resume = resume,
        reader = reader,
        copies = copies,
        commentLoader = comments,
        includeNsfw = includeNsfw,
        saveImage = saveImage,
        wanted = wanted,
        checkpoint = { checkpoints += it },
        active = active,
        nowEpochMillis = { now },
    )

    private fun page(vararg posts: Post) = OfflineSourceReader { _, _, _, _ -> OfflineSourcePage(posts.toList(), null) }
    private fun saved(account: String = ACCOUNT) = copies.copy(account, home.key)?.posts.orEmpty().map(Post::id)

    @Test
    fun aSaveReadsPagesUntilItHasThePostsThenEveryThreadAndPicture() = runBlocking {
        val cursors = mutableListOf<String?>()
        val comments = Comments { id -> if (id == "t3_p1") error("thread failed") else LOADED }
        val run = save(
            reader = { _, _, after, _ ->
                cursors += after
                val from = cursors.lastIndex * 30
                OfflineSourcePage((from until from + 30).map { post("p$it") }, "cursor-$from")
            },
            comments = comments,
        )

        assertEquals(listOf(null, "cursor-0"), cursors)
        assertEquals(OfflineSourceRun(posts = 50, threads = 49, images = 100), run)
        assertEquals((0 until 50).map { "t3_p$it" }, saved())
        assertTrue(comments.read.all { it.second == RedditCommentSort.BEST })
        assertTrue(images.contains("https://i.redd.it/p0-g.png"))
        assertEquals(emptyList<String>(), checkpoints.last().postIds)
    }

    @Test
    fun nsfwPicturesAreSavedOnlyWhileNsfwPostsAreShown() = runBlocking {
        val both = page(post("safe"), post("adult", nsfw = true))
        assertEquals(2, save(both, includeNsfw = false).images)
        assertFalse(images.contains("https://i.redd.it/adult.png"))
        assertEquals(4, save(both, includeNsfw = true).images)
    }

    @Test
    fun aFailedNightLeavesWhatWasThere() = runBlocking {
        val _ = save(page(post("old")))
        now += DAY
        val run = save(reader = { _, _, _, _ -> throw CommunityReadFailure(NO_NETWORK) })

        assertEquals(OfflineProblem.NO_CONNECTION, run.problem)
        assertEquals(listOf("t3_old"), saved())
        assertEquals(NIGHT, copies.copy(ACCOUNT, home.key)?.savedAtEpochMs)
        assertTrue(images.contains("https://i.redd.it/old.png"))
    }

    // OFFLINEREVIEW01_ANOTHER_ACTIVE_ACCOUNT_IS_A_WAIT_NOT_A_SIGN_IN_V1
    @Test
    fun aSaveForAnAccountNotInUseWaitsInsteadOfAskingToSignIn() = runBlocking {
        val _ = save(page(post("old")))
        now += DAY
        // The reader answers nothing for an account that is not the active one.
        val run = save(reader = { _, _, _, _ -> null }, active = { false })

        assertEquals(OfflineSourceRun(), run)
        assertEquals(listOf("t3_old"), saved())
        // Still signed in and active, a read that cannot start is a sign-in problem.
        assertEquals(OfflineProblem.SIGN_IN, save(reader = { _, _, _, _ -> null }).problem)
    }

    @Test
    fun aSourceTakenAwayWhileRedditAnsweredStoresNothing() = runBlocking {
        var chosen = true
        val run = save(
            reader = { _, _, _, _ ->
                chosen = false
                OfflineSourcePage(listOf(post("late")), null)
            },
            wanted = { chosen },
        )

        assertEquals(OfflineSourceRun(), run)
        assertNull(copies.copy(ACCOUNT, home.key))
        assertEquals(emptyList<OfflinePending>(), checkpoints)
    }

    @Test
    fun aStoppedSaveGoesOnWithWhatIsLeft() = runBlocking {
        // The network goes after two posts.
        val first = save(
            reader = page(post("a"), post("b"), post("c"), post("d"), post("e")),
            comments = Comments { id -> if (id in setOf("t3_a", "t3_b")) LOADED else UNREACHABLE },
        )
        assertEquals(OfflineProblem.NO_CONNECTION, first.problem)
        assertEquals("the posts are there at once", 5, saved().size)

        val left = checkpoints.last()
        val again = Comments()
        now += 60_000L
        val second = save(reader = { _, _, _, _ -> error("the posts are not read again") }, comments = again, resume = left.copy(postIds = listOf("t3_c", "t3_d", "t3_e")))

        assertEquals(listOf("t3_c", "t3_d", "t3_e"), again.read.map { it.first })
        assertEquals(5, second.posts)
        assertNull(second.problem)

        // The next night starts from the top.
        now += DAY
        val _ = save(reader = page(post("new")), resume = left)
        assertEquals("t3_new", saved().first())
    }

    @Test
    fun aRateLimitStopsTheSaveAtOnce() = runBlocking {
        val comments = Comments { limited() }
        val run = save(page(post("a"), post("b")), comments)

        assertEquals(OfflineProblem.RATE_LIMIT, run.problem)
        assertTrue(run.retryable)
        assertEquals(1, comments.read.size)
    }

    @Test
    fun aPictureGoesWithTheLastPostThatShowsIt() = runBlocking {
        val _ = save(page(post("mine"), post("shared")))
        val _ = save(page(post("theirs", picture = "shared")), account = OTHER)

        copies.remove(ACCOUNT, home.key)

        assertFalse(images.contains("https://i.redd.it/mine.png"))
        assertTrue("the other account still shows it", images.contains("https://i.redd.it/shared.png"))
        assertEquals(listOf("t3_theirs"), saved(OTHER))

        assertTrue(images.write("https://i.redd.it/from-an-older-version.png", ByteArray(5)))
        copies.removeAll(OTHER)
        assertEquals(0L, images.sizeBytes())
    }

    @Test
    fun whatRunsOutGoesAfterADayOfGraceWhenItIsSavedEveryNight() = runBlocking {
        val store = OfflineChoicesStore(context.getSharedPreferences("offline-test", 0))
        val choices = OfflineChoices(enabled = true, keep = OfflineKeep.ONE_DAY, sources = listOf(home.copy(savedAtEpochMillis = NIGHT, savedPosts = 1)))
        val _ = store.update(ACCOUNT) { choices }
        val _ = save(page(post("a")), keep = OfflineKeep.ONE_DAY)

        // The next night failed: still there. The one after: gone, and the source stays chosen.
        expireOfflineSources(ACCOUNT, choices, copies, store, NIGHT + DAY + 1_000L)
        assertEquals(listOf("t3_a"), saved())
        expireOfflineSources(ACCOUNT, choices, copies, store, NIGHT + 2 * DAY + 1_000L)
        assertEquals(emptyList<String>(), saved())
        assertNull(requireNotNull(store.readOrNull(ACCOUNT)).sources.single().savedAtEpochMillis)

        // A feed only saved by hand has no grace and leaves the list.
        val byHand = choices.copy(enabled = false, sources = choices.sources.map { it.copy(everyNight = false) })
        val _ = store.update(ACCOUNT) { byHand }
        val _ = save(page(post("a")), keep = OfflineKeep.ONE_DAY)
        expireOfflineSources(ACCOUNT, byHand, copies, store, NIGHT + DAY + 1_000L)
        assertEquals(emptyList<OfflineSource>(), requireNotNull(store.readOrNull(ACCOUNT)).sources)
    }

    @Test
    fun aRunIsShownOnItsSource() {
        val pending = OfflinePending(startedAtEpochMillis = 5L, postIds = listOf("t3_b"), total = 2, threads = 1, images = 4)
        val under = home.copy(problem = OfflineProblem.REDDIT).saved(pending, finished = false)
        assertEquals(5L, under.savedAtEpochMillis)
        assertEquals(2, under.savedPosts)
        assertNull(under.problem)
        assertNotNull("goes on from here", under.saved(OfflineSourceRun(2, 1, 4, OfflineProblem.NO_CONNECTION)).pending)
        assertNull(under.saved(OfflineSourceRun(2, 2, 8)).pending)
    }

    private companion object {
        const val ACCOUNT = "reddit:me"
        const val OTHER = "reddit:other"
        const val DAY = 24L * 60L * 60L * 1_000L
        const val NIGHT = 1_800_000_000_000L
        val LOADED = AuthenticatedRedditCommentResult.Loaded(comments = emptyList(), fromCache = false)
        val NO_NETWORK = FailureDetails(retryable = true, transportKind = NetworkTransportFailureKind.entries.first())
        val UNREACHABLE = AuthenticatedRedditCommentResult.Failed(
            kind = AuthenticatedRedditCommentFailureKind.TRANSPORT,
            retryable = true,
            details = NO_NETWORK,
        )
        fun limited() = AuthenticatedRedditCommentResult.Failed(
            kind = AuthenticatedRedditCommentFailureKind.HTTP,
            retryable = true,
            details = FailureDetails(httpStatusCode = 429),
        )
    }
}
