package io.github.brealorg.subshell.media

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * MEDIAPREVIEWHOST01 (owner 2026-12-04, r/pluribustv link post to an r/Spanish post): Reddit's
 * preview named the upload fggmyrk3195i1.jpeg on external-preview.redd.it, which answered 404
 * ("Image removed"); the same path and signature on preview.redd.it and the original on i.redd.it
 * answered 200 (measured with curl).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MediaPreviewHost01Test {
    private val png = ByteArrayOutputStream().also {
        Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()

    private fun client(requested: MutableList<String>, serves: (String) -> Boolean) = OkHttpClient.Builder()
        .addInterceptor(
            Interceptor { chain ->
                val url = chain.request().url.toString()
                requested += url
                val found = serves(url)
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(if (found) 200 else 404)
                    .message("scripted")
                    .body(
                        if (found) png.toResponseBody("image/png".toMediaType())
                        else "missing".toResponseBody("application/xml".toMediaType()),
                    )
                    .build()
            },
        )
        .build()

    @Test
    fun aGoneExternalPreviewOfARedditUploadIsReadFromPreviewReddIt() = runBlocking {
        val requested = CopyOnWriteArrayList<String>()
        val uri = "https://external-preview.redd.it/mph01aaa111.jpeg?width=1080&crop=smart&auto=webp&s=abc123"

        val result = RemoteImageLoader.load(uri, client(requested) { it.contains("://preview.redd.it/") })

        assertTrue(result is RemoteMediaLoadResult.Ready)
        assertEquals(
            listOf(uri, "https://preview.redd.it/mph01aaa111.jpeg?width=1080&crop=smart&auto=webp&s=abc123"),
            requested,
        )
    }

    @Test
    fun theOriginalOnIReddItIsTriedWhenThePreviewIsGoneToo() = runBlocking {
        val requested = CopyOnWriteArrayList<String>()
        val uri = "https://external-preview.redd.it/mph01bbb222.png?auto=webp&s=def456"
        val http = client(requested) { it.startsWith("https://i.redd.it/") }

        val first = RemoteImageLoader.load(uri, http)
        assertTrue(first is RemoteMediaLoadResult.Ready)
        assertEquals(
            listOf(uri, "https://preview.redd.it/mph01bbb222.png?auto=webp&s=def456", "https://i.redd.it/mph01bbb222.png"),
            requested,
        )
    }

    @Test
    fun savingReadsTheSameCopy() = runBlocking {
        val requested = CopyOnWriteArrayList<String>()
        val uri = "https://external-preview.redd.it/mph01ccc333.jpeg?auto=webp&s=0a1b"
        val file = File(Files.createTempDirectory("mph01").toFile(), "saved")

        val result = RemoteImageLoader.downloadToFile(uri, file, client(requested) { it.contains("://preview.redd.it/") })

        assertTrue(result is RemoteMediaLoadResult.Ready)
        assertTrue(file.length() > 0)
    }

    @Test
    fun onlyARedditUploadOnExternalPreviewHasCopies() {
        assertEquals(
            listOf(
                "https://preview.redd.it/fggmyrk3195i1.jpeg?auto=webp&s=760e",
                "https://i.redd.it/fggmyrk3195i1.jpeg",
            ),
            redditCopiesOfExternalPreview("https://external-preview.redd.it/fggmyrk3195i1.jpeg?auto=webp&s=760e"),
        )
        // A real external page's preview keeps its own host only.
        assertNull(redditCopiesOfExternalPreview("https://external-preview.redd.it/Xb3_kQ-9fLm2PqRsTuVw.jpg?auto=webp&s=1"))
        assertNull(redditCopiesOfExternalPreview("https://preview.redd.it/fggmyrk3195i1.jpeg?auto=webp&s=1"))
        assertNull(redditCopiesOfExternalPreview("https://i.redd.it/fggmyrk3195i1.jpeg"))
    }
}
