package io.github.brealorg.subshell.offline

import android.graphics.Bitmap
import io.github.brealorg.subshell.data.SampleData
import io.github.brealorg.subshell.media.RemoteImageLoader
import io.github.brealorg.subshell.media.RemoteMediaLoadResult
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * ISSUE265_SAVE_FOR_OFFLINE_V1 (owner 2026-10-27): "Save for offline" in the
 * Home menu stores the top 50 posts of the feed, each Best comment thread and
 * the posts' images (500 MB, least recently read go first); the image loader
 * reads saved images before the network. Videos are not saved. What a save
 * reads and in which order: OfflineNight02SaveTest (one storage for both saves).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Issue265SaveForOfflineTest {
    private val directory: File = Files.createTempDirectory("offline-images").toFile()

    @After
    fun tearDown() {
        RemoteImageLoader.offlineImageStore = null
        directory.deleteRecursively()
    }

    @Test
    fun theStoreKeepsImagesAndDropsTheLeastRecentlyReadOverItsLimit() {
        var now = 1_000L
        val store = OfflineImageStore(directory, maxBytes = 25, nowEpochMillis = { now })
        assertTrue(store.write("https://i.redd.it/a.png", ByteArray(10) { 1 }))
        now += 10_000
        assertTrue(store.write("https://i.redd.it/b.png", ByteArray(10) { 2 }))
        now += 10_000
        assertArrayEquals(ByteArray(10) { 1 }, store.read("https://i.redd.it/a.png"))
        now += 10_000
        assertTrue(store.write("https://i.redd.it/c.png", ByteArray(10) { 3 }))

        assertTrue(store.contains("https://i.redd.it/a.png"))
        assertFalse("b was read least recently", store.contains("https://i.redd.it/b.png"))
        assertTrue(store.contains("https://i.redd.it/c.png"))
        assertEquals(20L, store.sizeBytes())
        assertFalse("larger than the whole store", store.write("https://i.redd.it/big.png", ByteArray(26)))

        store.clear()
        assertEquals(0L, store.sizeBytes())
        assertNull(store.read("https://i.redd.it/a.png"))
    }

    private val base = SampleData.posts.first()

    @Test
    fun videosAreNotSavedOnlyTheirStillImages() {
        val video = base.copy(remoteImageUri = "https://i.redd.it/poster.png", remoteVideoUri = "https://v.redd.it/v/DASH.mp4", gallery = emptyList())
        assertEquals(listOf("https://i.redd.it/poster.png"), offlineImageUris(video, targetWidthPx = 0))
    }

    private val png = ByteArrayOutputStream().also {
        Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()

    private val offline = object : Call.Factory {
        override fun newCall(request: Request): Call = error("offline: no network in this test")
    }

    @Test
    fun theLoaderShowsASavedImageWithoutTheNetwork() = runBlocking {
        val store = OfflineImageStore(directory)
        store.write("https://i.redd.it/saved265.png", png)
        RemoteImageLoader.offlineImageStore = store

        val result = RemoteImageLoader.load("https://i.redd.it/saved265.png", callFactory = offline)

        assertTrue(result.toString(), result is RemoteMediaLoadResult.Ready)
    }

    @Test
    fun aRefusedAddressNeverGetsASavedImage() = runBlocking {
        val refused = "http://user:secret@insecure.example/saved265.png"
        val store = OfflineImageStore(directory)
        store.write(refused, png)
        RemoteImageLoader.offlineImageStore = store

        val result = RemoteImageLoader.load(refused, callFactory = offline)

        assertTrue(result.toString(), result is RemoteMediaLoadResult.Failed)
    }

    @Test
    fun savingUsesTheDisplayRulesAndStoresTheImage() = runBlocking {
        val store = OfflineImageStore(directory)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(png.toResponseBody("image/png".toMediaType())).build()
        }.build()

        assertTrue(RemoteImageLoader.saveForOffline("https://i.redd.it/fresh265.png", store, client))
        assertArrayEquals(png, store.read("https://i.redd.it/fresh265.png"))
        assertFalse("not an https public host", RemoteImageLoader.saveForOffline("http://10.0.0.1/x.png", store, client))
    }
}
