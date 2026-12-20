package io.github.brealorg.subshell.media

import android.graphics.Bitmap
import io.github.brealorg.subshell.offline.OfflineImageStore
import java.nio.ByteBuffer
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** COMMENTVIDEO01: the first frame is read from the start of one small copy, and no more than that. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RedditVideoPosterTest {
    private val index = sidx(firstSegment = 500)
    private val file = ByteArray(100) { 1 } + index + ByteArray(500) { 2 } + ByteArray(900) { 3 }
    private val requests = mutableListOf<Pair<String, String?>>()

    @After
    fun tearDown() {
        RemoteImageLoader.imageDiskCache = null
    }

    private fun sidx(firstSegment: Int): ByteArray = ByteBuffer.allocate(56).apply {
        putInt(56).put("sidx".toByteArray()).putInt(0).putInt(1).putInt(1_000).putInt(0).putInt(0)
        putShort(0).putShort(2)
        putInt(firstSegment).putInt(4_000).putInt(0)
        putInt(900).putInt(4_000).putInt(0)
    }.array()

    private fun playlist(base: String = "") = """
        <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" mediaPresentationDuration="PT18.368S" type="static"><Period>
        <AdaptationSet contentType="video">
        ${listOf(220 to 392, 480 to 854, 720 to 1280).joinToString("") { (w, h) ->
        """<Representation bandwidth="1" codecs="avc1.4d401e" id="$w" mimeType="video/mp4" width="$w" height="$h">
        <BaseURL>${base}CMAF_$w.mp4</BaseURL><SegmentBase indexRange="100-155"><Initialization range="0-99"/></SegmentBase>
        </Representation>"""
    }}
        </AdaptationSet></Period></MPD>
    """.trimIndent().toByteArray()

    private fun network(playlist: ByteArray = playlist(), ranges: Boolean = true, code: Int = 200): Call.Factory {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request: Request = chain.request()
            val range = request.header("Range")
            requests += request.url.toString() to range
            val bytes = when {
                request.url.encodedPath.endsWith(".mpd") -> playlist
                range != null && ranges -> range.removePrefix("bytes=").split('-')
                    .let { (from, to) -> file.copyOfRange(from.toInt(), to.toInt() + 1) }
                else -> file
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("x")
                .code(if (code != 200) code else if (range != null && ranges) 206 else 200)
                .body(bytes.toResponseBody(null)).build()
        }.build()
        return client
    }

    private fun frame() = Bitmap.createBitmap(48, 85, Bitmap.Config.ARGB_8888)

    @Test
    fun onlyTheFirstSegmentOfTheSmallestSharpCopyIsRead() = runBlocking<Unit> {
        var video: ByteArray? = null
        val result = loadRedditVideoPoster("abc123", network()) { bytes ->
            video = bytes
            frame()
        }
        val poster = (result as RemoteMediaLoadResult.Ready).value
        assertEquals(18_368L, poster.durationMs)
        assertTrue(poster.jpeg.isNotEmpty())
        assertArrayEquals(file.copyOfRange(0, 656), video)
        assertEquals(
            listOf(
                "https://v.redd.it/abc123/DASHPlaylist.mpd" to null,
                "https://v.redd.it/abc123/CMAF_480.mp4" to "bytes=0-155",
                "https://v.redd.it/abc123/CMAF_480.mp4" to "bytes=156-655",
            ),
            requests,
        )
    }

    @Test
    fun aPlaylistThatNamesAnotherHostIsNotFollowed() = runBlocking<Unit> {
        val result = loadRedditVideoPoster("abc123", network(playlist("https://example.org/"))) { frame() }
        assertTrue(result is RemoteMediaLoadResult.Failed)
        assertEquals(1, requests.size)
    }

    @Test
    fun aWholeFileInsteadOfTheRangeIsRefused() = runBlocking<Unit> {
        assertTrue(loadRedditVideoPoster("abc123", network(ranges = false)) { frame() } is RemoteMediaLoadResult.Failed)
    }

    @Test
    fun aVideoThatIsGoneOrCannotBeReadFails() = runBlocking<Unit> {
        val gone = loadRedditVideoPoster("abc123", network(code = 404)) { frame() } as RemoteMediaLoadResult.Failed
        assertTrue(gone.details.isRemoteMediaGone())
        assertTrue(loadRedditVideoPoster("abc123", network("nonsense".toByteArray())) { frame() } is RemoteMediaLoadResult.Failed)
        assertTrue(loadRedditVideoPoster("abc123", network()) { null } is RemoteMediaLoadResult.Failed)
    }

    @Test
    fun anIndexThatPromisesTooMuchIsRefused() {
        assertEquals(656L, firstSegmentEnd(index, 156L))
        assertNull(firstSegmentEnd(sidx(firstSegment = 50_000_000), 156L))
        assertNull(firstSegmentEnd(sidx(firstSegment = 0), 156L))
        assertNull(firstSegmentEnd(index.copyOf(20), 156L))
        assertNull(firstSegmentEnd(ByteArray(56), 156L))
    }

    @Test
    fun aPosterSeenBeforeNeedsNoNetworkAndKeepsItsLength() = runBlocking<Unit> {
        val directory = Files.createTempDirectory("poster").toFile()
        val uri = redditVideoPosterUri("cached1")
        val store = OfflineImageStore(directory)
        val jpeg = java.io.ByteArrayOutputStream().also { frame().compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
        store.write(uri, jpeg)
        store.write("$uri#duration", "18368".toByteArray())
        RemoteImageLoader.imageDiskCache = store
        assertNull(RemoteImageLoader.videoDurationMs(uri))
        RemoteImageLoader.load(uri, network())
        assertEquals(18_368L, RemoteImageLoader.videoDurationMs(uri))
        assertTrue(requests.isEmpty())
        directory.deleteRecursively()
    }

    @Test
    fun onlyAPlainMediaIdIsAPosterAddress() {
        assertEquals("abc1", redditVideoPosterMediaId(redditVideoPosterUri("abc1")))
        for (other in listOf("https://v.redd.it/abc1", redditVideoPosterUri(""), redditVideoPosterUri("../x"))) {
            assertNull(other, redditVideoPosterMediaId(other))
        }
    }
}
