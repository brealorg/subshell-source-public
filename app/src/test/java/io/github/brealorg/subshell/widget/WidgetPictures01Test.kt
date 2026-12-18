package io.github.brealorg.subshell.widget

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceTheme
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasTestTag
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.model.ActivityKind
import io.github.brealorg.subshell.model.GalleryItem
import io.github.brealorg.subshell.model.InboxItem
import io.github.brealorg.subshell.model.MediaFormat
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import io.github.brealorg.subshell.model.ScaledImage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * WIDGETPICTURES01 (owner, after #326: pictures in the widgets and a setup of their own):
 * which posts get a picture, where it comes from, when it is drawn, the Inbox kind icons and
 * the widget's stored look.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WidgetPictures01Test {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    private fun post(
        id: String = "t3_a",
        image: String? = "https://i.redd.it/a.jpg",
        nsfw: Boolean = false,
        spoiler: Boolean = false,
        gallery: List<GalleryItem> = emptyList(),
    ) = Post(
        id = id,
        community = "r/pics",
        author = "someone",
        age = "1h",
        title = "A picture",
        score = 10,
        comments = 2,
        kind = if (image != null) PostKind.IMAGE else PostKind.TEXT,
        nsfw = nsfw,
        spoiler = spoiler,
        remoteImageUri = image,
        scaledImages = listOf(ScaledImage("https://preview.redd.it/a.jpg?width=216", 216), ScaledImage("https://preview.redd.it/a.jpg?width=1080", 1080)),
        gallery = gallery,
    )

    @Test
    fun aPostWithAPictureGivesItsRowOneAndAnNsfwOrSpoilerPostNever() {
        assertEquals("https://i.redd.it/a.jpg", post().widgetPicture()?.original)
        assertNull(post(nsfw = true).widgetPicture())
        assertNull(post(spoiler = true).widgetPicture())
        assertNull(post(image = null).widgetPicture())
        val gallery = post(
            image = null,
            gallery = listOf(
                GalleryItem(id = "v", label = "", format = MediaFormat.VIDEO, remoteImageUri = "https://i.redd.it/v.mp4"),
                GalleryItem(id = "g", label = "", format = MediaFormat.IMAGE, remoteImageUri = "https://i.redd.it/g.jpg"),
            ),
        )
        assertEquals("https://i.redd.it/g.jpg", gallery.widgetPicture()?.original)

        val content = postsWidgetContent("reddit:me", PostsWidgetSource.Home, listOf(post()), false, false, emptySet())
        assertEquals("https://i.redd.it/a.jpg", (content as PostsWidgetContent.Shown).rows.single().picture?.original)
    }

    @Test
    fun anInboxRowKnowsItsKind() {
        val item = InboxItem(id = "t4_a", kind = ActivityKind.MENTION, title = "Mentioned you", sender = "x", age = "1h", preview = "hi")
        val content = inboxWidgetContent("reddit:me", listOf(item), emptySet(), hidesContent = false)
        assertEquals(ActivityKind.MENTION, (content as InboxWidgetContent.Shown).rows.single().kind)
        ActivityKind.entries.forEach { kind -> context.resources.getDrawable(inboxWidgetKindIcon(kind), null) }
    }

    @Test
    fun aStoredCopyIsUsedFirstAndOnlyAMissingOneIsDownloadedAtTheSquaresSize() = runBlocking {
        val asked = mutableListOf<String>()
        val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        val pictures = mapOf(
            "stored" to post().widgetPicture()!!,
            "missing" to post().widgetPicture()!!.copy(original = "https://i.redd.it/b.jpg", scaled = listOf(ScaledImage("https://preview.redd.it/b.jpg?width=216", 216), ScaledImage("https://preview.redd.it/b.jpg?width=640", 640))),
        )
        val shown = widgetPictures(
            context,
            pictures,
            sizePx = 168,
            load = { uri, _ -> synchronized(asked) { asked += uri }; bitmap },
            isStored = { uri -> uri == "https://preview.redd.it/a.jpg?width=1080" },
        )
        assertEquals(setOf("stored", "missing"), shown.keys)
        assertEquals(
            setOf("https://preview.redd.it/a.jpg?width=1080", "https://preview.redd.it/b.jpg?width=216"),
            asked.toSet(),
        )
    }

    @Test
    fun aPictureThatFailsIsLeftOutAndTheRestStay() = runBlocking {
        val shown = widgetPictures(
            context,
            mapOf("a" to post().widgetPicture()!!, "b" to post().widgetPicture()!!.copy(original = "https://i.redd.it/b.jpg", scaled = emptyList())),
            sizePx = 168,
            load = { uri, _ -> if ("b.jpg" in uri) null else Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888) },
            isStored = { false },
        )
        assertEquals(setOf("a"), shown.keys)
    }

    @Test
    fun theSquareIsTheMiddleOfThePicture() {
        val wide = Bitmap.createBitmap(300, 100, Bitmap.Config.ARGB_8888)
        val square = centreSquare(wide, 50)!!
        assertEquals(50, square.width)
        assertEquals(50, square.height)
    }

    @Test
    fun eachWidgetKeepsItsOwnLookUntilItIsRemoved() {
        assertEquals(WidgetLook(pictures = true, background = WidgetBackground.THEME), WidgetLookStore.read(context, 41))
        WidgetLookStore.write(context, 41, WidgetLook(pictures = false, background = WidgetBackground.NEUTRAL))
        assertEquals(WidgetLook(pictures = false, background = WidgetBackground.NEUTRAL), WidgetLookStore.read(context, 41))
        assertEquals(WidgetLook(), WidgetLookStore.read(context, 42))
        WidgetLookStore.forget(context, intArrayOf(41))
        assertEquals(WidgetLook(), WidgetLookStore.read(context, 41))
    }

    private val postsShown = PostsWidgetContent.Shown(
        source = PostsWidgetSource.Home,
        rows = listOf(
            PostsWidgetRow("t3_a", "A picture", "pics", 10, 2, "https://www.reddit.com/r/pics/", picture = WidgetPicture("https://i.redd.it/a.jpg", emptyList())),
            PostsWidgetRow("t3_b", "Text only", "pics", 10, 2, "https://www.reddit.com/r/pics/"),
        ),
    )
    private val pictureBitmaps = mapOf("t3_a" to Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888))

    @Test
    fun aWideWidgetDrawsTheRowsPicture() = runGlanceAppWidgetUnitTest {
        setAppWidgetSize(DpSize(300.dp, 300.dp))
        setContext(context)
        provideComposable { GlanceTheme { PostsWidgetBody(postsShown, PostsWidgetActions(context), WidgetLook(), pictureBitmaps) } }
        onAllNodes(hasTestTag(WIDGET_PICTURE_TAG)).assertCountEquals(1)
    }

    @Test
    fun aNarrowWidgetOrPicturesOffDrawsTextAlone() {
        runGlanceAppWidgetUnitTest {
            setAppWidgetSize(DpSize(200.dp, 300.dp))
            setContext(context)
            provideComposable { GlanceTheme { PostsWidgetBody(postsShown, PostsWidgetActions(context), WidgetLook(), pictureBitmaps) } }
            onAllNodes(hasTestTag(WIDGET_PICTURE_TAG)).assertCountEquals(0)
        }
        runGlanceAppWidgetUnitTest {
            setAppWidgetSize(DpSize(300.dp, 300.dp))
            setContext(context)
            provideComposable { GlanceTheme { PostsWidgetBody(postsShown, PostsWidgetActions(context), WidgetLook(pictures = false), pictureBitmaps) } }
            onAllNodes(hasTestTag(WIDGET_PICTURE_TAG)).assertCountEquals(0)
        }
    }

    @Test
    fun aWideInboxWidgetShowsEachRowsKindAndANarrowOneDoesNot() {
        val inbox = InboxWidgetContent.Shown(
            accountStableId = "reddit:me",
            unreadCount = 1,
            rows = listOf(
                InboxWidgetRow("t1_a", "a", "Replied", "x", true, 1_000, ActivityKind.REPLY),
                InboxWidgetRow("t4_b", "b", "Message", "y", false, 1_000, ActivityKind.MESSAGE),
            ),
        )
        runGlanceAppWidgetUnitTest {
            setAppWidgetSize(DpSize(300.dp, 300.dp))
            setContext(context)
            provideComposable { GlanceTheme { InboxWidgetBody(inbox, 2_000, InboxWidgetActions(context)) } }
            onAllNodes(hasTestTag(WIDGET_KIND_ICON_TAG)).assertCountEquals(2)
        }
        runGlanceAppWidgetUnitTest {
            setAppWidgetSize(DpSize(200.dp, 300.dp))
            setContext(context)
            provideComposable { GlanceTheme { InboxWidgetBody(inbox, 2_000, InboxWidgetActions(context)) } }
            onAllNodes(hasTestTag(WIDGET_KIND_ICON_TAG)).assertCountEquals(0)
        }
    }
}
