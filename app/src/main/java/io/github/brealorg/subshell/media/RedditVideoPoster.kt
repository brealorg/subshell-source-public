package io.github.brealorg.subshell.media

import android.graphics.Bitmap
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.annotation.OptIn as AndroidxOptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.dash.manifest.DashManifest
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.dash.manifest.Representation
import io.github.brealorg.subshell.data.error.FailureDetails
import io.github.brealorg.subshell.data.error.LocalFailureKind
import io.github.brealorg.subshell.data.network.NetworkProtocolFailureKind
import io.github.brealorg.subshell.data.network.isRetryableHttpStatus
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

// COMMENTVIDEO01_A_VIDEO_IN_A_COMMENT_HAS_A_STILL_PICTURE_V1
// Reddit names no still picture for a video uploaded in a comment or a text post. The first frame
// is read from the video itself: the DASH playlist names the copies, the copy's index says where
// its first segment ends, and only that much of one small copy is read (about half a megabyte).
// [RemoteImageLoader] keeps the frame as a picture under an address of its own, so it is cached,
// trimmed and shown like any other picture.

private const val REDDIT_VIDEO_POSTER_PREFIX = "subshell-video-poster://"
private const val REDDIT_VIDEO_HOST = "v.redd.it"

/** The address [RemoteImageLoader] knows the first frame of Reddit video [mediaId] by. */
internal fun redditVideoPosterUri(mediaId: String): String = REDDIT_VIDEO_POSTER_PREFIX + mediaId

internal fun redditVideoPosterMediaId(uri: String): String? =
    uri.takeIf { it.startsWith(REDDIT_VIDEO_POSTER_PREFIX) }
        ?.removePrefix(REDDIT_VIDEO_POSTER_PREFIX)
        ?.takeIf { id -> id.isNotEmpty() && id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' } }

internal class RedditVideoPoster(val jpeg: ByteArray, val durationMs: Long?)

/** The bytes of one copy of the video that hold its first frame. */
internal data class VideoPosterSource(val url: HttpUrl, val indexStart: Long, val indexLength: Long)

/**
 * The smallest copy whose short side is at least [POSTER_SHORT_SIDE] (the largest when none is),
 * on Reddit's video host and with an index; null when the playlist names none.
 */
@AndroidxOptIn(UnstableApi::class)
internal fun videoPosterSource(manifest: DashManifest): VideoPosterSource? {
    if (manifest.periodCount == 0) return null
    val copies = manifest.getPeriod(0).adaptationSets
        .filter { it.type == C.TRACK_TYPE_VIDEO }
        .flatMap { it.representations }
        .filterIsInstance<Representation.SingleSegmentRepresentation>()
        .mapNotNull { copy ->
            val index = copy.indexUri ?: return@mapNotNull null
            val url = copy.baseUrls.firstOrNull()?.url?.toHttpUrlOrNull() ?: return@mapNotNull null
            if (!url.isHttps || url.host != REDDIT_VIDEO_HOST || index.length <= 0L) return@mapNotNull null
            minOf(copy.format.width, copy.format.height) to VideoPosterSource(url, index.start, index.length)
        }
        .sortedBy { (shortSide, _) -> shortSide }
    return (copies.firstOrNull { (shortSide, _) -> shortSide >= POSTER_SHORT_SIDE } ?: copies.lastOrNull())?.second
}

/** Where the first segment ends, from the segment index (ISO 14496-12 `sidx`) that ends at [indexEnd]. */
internal fun firstSegmentEnd(index: ByteArray, indexEnd: Long): Long? {
    val box = ByteBuffer.wrap(index)
    if (index.size < 32 || String(index, 4, 4, Charsets.US_ASCII) != "sidx") return null
    val long = box.get(8).toInt() != 0
    val references = if (long) 40 else 32
    if (index.size < references + 4) return null
    val firstOffset = if (long) box.getLong(28) else box.getInt(24).toLong() and 0xFFFFFFFFL
    val size = box.getInt(references).toLong() and 0x7FFFFFFFL
    if (box.getShort(references - 2).toInt() == 0 || firstOffset < 0L || size == 0L) return null
    return (indexEnd + firstOffset + size).takeIf { it in 1..POSTER_MAX_BYTES }
}

/** [firstFrame] is a parameter so a test can stand in for Android's decoder. */
@AndroidxOptIn(UnstableApi::class)
internal suspend fun loadRedditVideoPoster(
    mediaId: String,
    callFactory: Call.Factory,
    firstFrame: (ByteArray) -> Bitmap? = ::firstVideoFrame,
): RemoteMediaLoadResult<RedditVideoPoster> = try {
    withContext(Dispatchers.IO) {
        val playlistUrl = "https://$REDDIT_VIDEO_HOST/$mediaId/DASHPlaylist.mpd"
        val playlist = callFactory.readBytes(playlistUrl.toHttpUrlOrNull() ?: throw PosterUnreadable(), null)
        val manifest = DashManifestParser().parse(Uri.parse(playlistUrl), playlist.inputStream())
        val source = videoPosterSource(manifest) ?: throw PosterUnreadable()
        val indexEnd = source.indexStart + source.indexLength
        if (indexEnd > PLAYLIST_MAX_BYTES) throw PosterUnreadable()
        val head = callFactory.readBytes(source.url, 0L until indexEnd)
        val segmentEnd = firstSegmentEnd(
            head.copyOfRange(source.indexStart.toInt(), head.size),
            indexEnd,
        ) ?: throw PosterUnreadable()
        val jpeg = RemoteMediaMemoryBudget.shared.withReservation(segmentEnd * 2) {
            val video = head + callFactory.readBytes(source.url, indexEnd until segmentEnd)
            val frame = firstFrame(video) ?: throw PosterUnreadable()
            ByteArrayOutputStream().also { frame.compress(Bitmap.CompressFormat.JPEG, POSTER_JPEG_QUALITY, it) }.toByteArray()
        }
        RemoteMediaLoadResult.Ready(RedditVideoPoster(jpeg, manifest.durationMs.takeIf { it > 0L }))
    }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failed: PosterRequestFailed) {
    RemoteMediaLoadResult.Failed(failed.details)
} catch (_: PosterUnreadable) {
    RemoteMediaLoadResult.Failed(FailureDetails(retryable = false, localKind = LocalFailureKind.DECODING))
} catch (_: androidx.media3.common.ParserException) {
    RemoteMediaLoadResult.Failed(FailureDetails(retryable = false, localKind = LocalFailureKind.DECODING))
} catch (_: OutOfMemoryError) {
    RemoteMediaLoadResult.Failed(FailureDetails(retryable = false, localKind = LocalFailureKind.DECODING))
} catch (error: IOException) {
    RemoteMediaLoadResult.Failed(with(RemoteImageLoader) { error.toFailureDetails() })
}

private class PosterUnreadable : Exception()

private class PosterRequestFailed(val details: FailureDetails) : Exception()

/** [range] null: a whole small file. A range the server ignored or cut short is a failure. */
private suspend fun Call.Factory.readBytes(url: HttpUrl, range: LongRange?): ByteArray {
    val job = currentCoroutineContext()[Job]
    val request = Request.Builder().url(url).get()
    if (range != null) request.header("Range", "bytes=${range.first}-${range.last}")
    val call = newCall(request.build())
    return with(RemoteImageLoader) { call.awaitResponse() }.use { response ->
        if (response.code != if (range == null) 200 else 206) {
            throw PosterRequestFailed(
                if (response.isSuccessful) {
                    FailureDetails(retryable = false, protocolKind = NetworkProtocolFailureKind.UNEXPECTED_CONTENT_TYPE)
                } else {
                    FailureDetails(httpStatusCode = response.code, retryable = isRetryableHttpStatus(response.code))
                },
            )
        }
        val wanted = range?.let { it.last - it.first + 1 }
        val bytes = readBoundedMediaBytes(
            input = response.body.byteStream(),
            declaredLength = response.body.contentLength(),
            maxBytes = wanted ?: PLAYLIST_MAX_BYTES,
            stillWanted = { job?.isActive != false },
        ) ?: throw PosterUnreadable()
        if (wanted != null && bytes.size.toLong() != wanted) throw PosterUnreadable()
        bytes
    }
}

internal fun firstVideoFrame(video: ByteArray): Bitmap? {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(ByteArrayMediaDataSource(video))
        retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
    } catch (_: RuntimeException) {
        // The platform throws plain runtime exceptions for a file it cannot read.
        null
    } finally {
        retriever.release()
    }
}

private class ByteArrayMediaDataSource(private val bytes: ByteArray) : MediaDataSource() {
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position >= bytes.size) return -1
        val count = minOf(size, bytes.size - position.toInt())
        bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
        return count
    }

    override fun getSize(): Long = bytes.size.toLong()

    override fun close() = Unit
}

private const val POSTER_SHORT_SIDE = 480
private const val POSTER_JPEG_QUALITY = 85
private const val PLAYLIST_MAX_BYTES = 256L * 1_024L
private const val POSTER_MAX_BYTES = 4L * 1_024L * 1_024L
