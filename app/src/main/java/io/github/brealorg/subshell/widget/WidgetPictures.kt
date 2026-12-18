package io.github.brealorg.subshell.widget

import android.content.Context
import android.graphics.Bitmap
import androidx.core.content.edit
import io.github.brealorg.subshell.media.RemoteImageCover
import io.github.brealorg.subshell.media.RemoteImageLoader
import io.github.brealorg.subshell.media.RemoteMediaLoadResult
import io.github.brealorg.subshell.model.MediaFormat
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.ScaledImage
import io.github.brealorg.subshell.model.feedImageUri
import io.github.brealorg.subshell.offline.OfflineImageStore
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * WIDGETPICTURES01_A_WIDGET_HAS_ITS_OWN_SETUP_V1 (owner, after #326: "kanskje en settings for
 * widgets og gi brukeren valget"): each widget keeps its own look, chosen in its setup (Android
 * 12+ offers it again from the widget's Reconfigure): pictures on or off (Posts) and a background
 * in the theme's colour (Google's, the default) or neutral. Device-local, never backed up,
 * forgotten with the widget.
 */
internal data class WidgetLook(
    val pictures: Boolean = true,
    val background: WidgetBackground = WidgetBackground.THEME,
)

internal enum class WidgetBackground { THEME, NEUTRAL }

internal object WidgetLookStore {
    private const val PREFERENCES = "subshell_widgets"
    private const val PICTURES_KEY_PREFIX = "widget_pictures."
    private const val BACKGROUND_KEY_PREFIX = "widget_background."

    fun read(context: Context, appWidgetId: Int): WidgetLook {
        val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        return WidgetLook(
            pictures = preferences.getBoolean(PICTURES_KEY_PREFIX + appWidgetId, true),
            background = preferences.getString(BACKGROUND_KEY_PREFIX + appWidgetId, null)
                ?.let { stored -> WidgetBackground.entries.firstOrNull { it.name == stored } }
                ?: WidgetBackground.THEME,
        )
    }

    fun write(context: Context, appWidgetId: Int, look: WidgetLook) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit {
            putBoolean(PICTURES_KEY_PREFIX + appWidgetId, look.pictures)
            putString(BACKGROUND_KEY_PREFIX + appWidgetId, look.background.name)
        }
    }

    fun forget(context: Context, appWidgetIds: IntArray) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit {
            appWidgetIds.forEach { id ->
                remove(PICTURES_KEY_PREFIX + id)
                remove(BACKGROUND_KEY_PREFIX + id)
            }
        }
    }
}

/**
 * WIDGETPICTURES01_A_POST_ROW_SHOWS_ITS_PICTURE_V1: the picture a Posts widget row may show, as
 * the feed card's copies. None for an NSFW or spoiler post (the widget has no tap to reveal), and
 * none for a post without one (text, polls).
 */
internal data class WidgetPicture(val original: String, val scaled: List<ScaledImage>)

internal fun Post.widgetPicture(): WidgetPicture? {
    if (nsfw || spoiler) return null
    remoteImageUri?.takeIf(String::isNotBlank)?.let { image -> return WidgetPicture(image, scaledImages) }
    val first = gallery.firstOrNull { item -> item.format == MediaFormat.IMAGE && !item.remoteImageUri.isNullOrBlank() }
        ?: return null
    return WidgetPicture(first.remoteImageUri!!, first.scaledImages)
}

/** A row's picture is drawn this many dp square; the copy is decoded to it. */
internal const val WIDGET_PICTURE_DP = 56

/** Below this width a widget shows text alone (pictures and icons would squeeze it). */
internal const val WIDGET_PICTURES_MIN_WIDTH_DP = 240

private const val WIDGET_PICTURE_MAX_PX = 192
private const val WIDGET_PICTURE_DOWNLOADS_AT_ONCE = 4
private const val WIDGET_PICTURE_TIMEOUT_MS = 8_000L

/**
 * WIDGETPICTURES01_A_STORED_PICTURE_IS_USED_FIRST_V1 and
 * WIDGETPICTURES01_A_MISSING_PICTURE_IS_DOWNLOADED_V1 (owner: "Nedlasting på alt nett"): each
 * row's picture comes from the app's own stores when a copy is there (the feed's, the offline
 * copy's), else the smallest of Reddit's copies that fills the square is read through the image
 * loader, with every check display makes (HTTPS, hosts, redirects, type, size); it then stays in
 * the image cache for the next drawing. Never Reddit's API. A picture that does not come in time
 * is left out of this drawing.
 */
internal suspend fun widgetPictures(
    context: Context,
    pictures: Map<String, WidgetPicture>,
    sizePx: Int = widgetPictureSizePx(context),
    load: suspend (String, Int) -> Bitmap? = ::loadWidgetPicture,
    isStored: suspend (String) -> Boolean = { uri -> RemoteImageLoader.isStoredLocally(uri) },
): Map<String, Bitmap> {
    if (pictures.isEmpty()) return emptyMap()
    useTheAppsImageStores(context)
    val permits = Semaphore(WIDGET_PICTURE_DOWNLOADS_AT_ONCE)
    return coroutineScope {
        pictures.map { (id, picture) ->
            async {
                permits.withPermit {
                    val bitmap = withTimeoutOrNull(WIDGET_PICTURE_TIMEOUT_MS) {
                        val uri = widgetPictureCandidates(picture, sizePx, context.resources.displayMetrics.widthPixels)
                            .firstOrNull { candidate -> isStored(candidate) }
                            ?: feedImageUri(picture.original, picture.scaled, sizePx)
                            ?: return@withTimeoutOrNull null
                        load(uri, sizePx)
                    }
                    bitmap?.let { id to it }
                }
            }
        }.awaitAll().filterNotNull().toMap()
    }
}

/**
 * The copies the app may already hold, most likely first: the feed's own (chosen for the
 * screen's narrow side), then each copy big enough for the square, then the original.
 */
internal fun widgetPictureCandidates(picture: WidgetPicture, sizePx: Int, screenWidthPx: Int): List<String> =
    buildList {
        feedImageUri(picture.original, picture.scaled, screenWidthPx)?.let(::add)
        picture.scaled.filter { copy -> copy.width >= sizePx }.sortedBy(ScaledImage::width).forEach { add(it.uri) }
        add(picture.original)
    }.distinct()

internal fun widgetPictureSizePx(context: Context): Int =
    (WIDGET_PICTURE_DP * context.resources.displayMetrics.density).toInt().coerceIn(1, WIDGET_PICTURE_MAX_PX)

/**
 * The image cache and the offline copies are set by the activity; a widget drawn in a process
 * started for it (a launcher update, a background check) uses the same folders.
 */
private fun useTheAppsImageStores(context: Context) {
    val app = context.applicationContext
    if (RemoteImageLoader.imageDiskCache == null) RemoteImageLoader.imageDiskCache = OfflineImageStore.forImageCache(app)
    if (RemoteImageLoader.offlineImageStore == null) RemoteImageLoader.offlineImageStore = OfflineImageStore.forContext(app)
}

/** Decoded to the square and cropped to it, a bitmap of the widget's own (never a cached one). */
private suspend fun loadWidgetPicture(uri: String, sizePx: Int): Bitmap? {
    val loaded = try {
        RemoteImageLoader.load(uri, cover = RemoteImageCover(sizePx, sizePx))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        return null
    }
    val bitmap = (loaded as? RemoteMediaLoadResult.Ready)?.value ?: return null
    return withContext(Dispatchers.Default) { centreSquare(bitmap, sizePx) }
}

/** The middle square of [source], [sizePx] on a side. */
internal fun centreSquare(source: Bitmap, sizePx: Int): Bitmap? {
    if (source.width <= 0 || source.height <= 0) return null
    val side = minOf(source.width, source.height)
    val left = (source.width - side) / 2
    val top = (source.height - side) / 2
    return try {
        val cropped = Bitmap.createBitmap(source, left, top, side, side)
        val scaled = Bitmap.createScaledBitmap(cropped, sizePx, sizePx, true)
        if (scaled === source) scaled.copy(Bitmap.Config.ARGB_8888, false) else scaled
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }
}
