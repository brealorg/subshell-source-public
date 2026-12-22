package io.github.brealorg.subshell.ui.components

import io.github.brealorg.subshell.R
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import io.github.brealorg.subshell.ui.screens.commentViewerSourceKey
import io.github.brealorg.subshell.ui.screens.viewerSource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import io.github.brealorg.subshell.model.RemoteCommentMedia
import io.github.brealorg.subshell.model.RemoteCommentMediaKind
import io.github.brealorg.subshell.model.projectCommentContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.testTag
import io.github.brealorg.subshell.media.RemoteImageLoader
import io.github.brealorg.subshell.media.formatVideoPlaybackTime
import io.github.brealorg.subshell.media.redditVideoPosterUri
import io.github.brealorg.subshell.model.uploadedRedditVideoMediaId
import androidx.compose.ui.semantics.Role
import io.github.brealorg.subshell.ui.symbols.Symbols

/**
 * ISSUE310_COMMENT_PICTURES_FOLLOW_A_SETTING_V1: whether pictures and GIFs in comments
 * load by themselves (Settings › Media & links › Load pictures in comments, read
 * against the network) and whether a GIF plays by itself (video autoplay's answer, as
 * a feed GIF). The default is the behaviour before the setting.
 */
internal data class CommentMediaPolicy(
    val loadAutomatically: Boolean = true,
    val gifsPlay: Boolean = true,
)

internal val LocalCommentMediaPolicy = compositionLocalOf { CommentMediaPolicy() }

/**
 * ISSUE310B_THE_SETTING_IS_FOR_COMMENTS_ONLY_V1 (review 2026-11-21): pictures that are not in
 * a comment (an open post's own text, the preview of the reader's reply) show as before the
 * setting, whatever "Load pictures in comments" says.
 */
@Composable
internal fun PicturesOutsideComments(content: @Composable () -> Unit) {
    androidx.compose.runtime.CompositionLocalProvider(LocalCommentMediaPolicy provides CommentMediaPolicy(), content)
}

internal const val COMMENT_MEDIA_PLACEHOLDER_TEST_TAG = "comment-media-placeholder"
internal const val COMMENT_GIF_TEST_TAG = "comment-gif"
internal const val COMMENT_PICTURE_TEST_TAG = "comment-picture"

// ISSUE19_INLINE_COMMENT_IMAGE_FULLSCREEN_V1
@Composable
internal fun CommentContent(
    source: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    onMediaClick: (RemoteCommentMedia) -> Unit = {},
    highlight: MarkdownHighlight? = null,
    selectable: Boolean = false,
) {
    val projection = remember(source) { projectCommentContent(source) }
    var mediaActionTarget by remember(source) { mutableStateOf<RemoteMediaTarget?>(null) }
    mediaActionTarget?.let { target ->
        RemoteMediaActionsSheet(
            target = target,
            onDismiss = { mediaActionTarget = null },
        )
    }
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        if (projection.displayText.isNotBlank()) {
            MarkdownText(
                text = projection.displayText,
                color = color,
                highlight = highlight,
                // ISSUE235: only the text; the media keep their own long press.
                selectable = selectable,
            )
        }
        projection.media.forEach { media ->
            RemoteCommentMediaPreview(
                media = media,
                onImageClick = { onMediaClick(media) },
                onLongClick = { mediaActionTarget = media.actionTarget() },
            )
        }
    }
}

@Composable
internal fun RemoteCommentMediaPreviews(
    source: String,
    modifier: Modifier = Modifier,
    onMediaClick: (RemoteCommentMedia) -> Unit = {},
) {
    val media = remember(source) { projectCommentContent(source).media }
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        media.forEach { item ->
            RemoteCommentMediaPreview(
                media = item,
                onImageClick = { onMediaClick(item) },
            )
        }
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun RemoteCommentMediaPreview(
    media: RemoteCommentMedia,
    onImageClick: () -> Unit,
    // ISSUE310B_NO_LONG_PRESS_WITHOUT_ACTIONS_V1 (review 2026-11-21): profile previews have
    // no media actions; TalkBack must not offer a long press that does nothing.
    onLongClick: (() -> Unit)? = null,
) {
    val policy = LocalCommentMediaPolicy.current
    if (media.kind == RemoteCommentMediaKind.VIDEO) {
        CommentVideoTile(media = media, onLongClick = onLongClick)
        return
    }
    val mediaActionsLabel = onLongClick?.let { stringResource(R.string.comp_media_actions) }
    // One picture at a time: a tap loads this one, and it stays loaded while the
    // comment is on screen or comes back to it.
    var loadRequested by rememberSaveable(media.uri) { mutableStateOf(false) }
    if (!policy.loadAutomatically && !loadRequested) {
        CommentMediaPlaceholder(
            gif = media.kind == RemoteCommentMediaKind.GIF,
            onLoad = { loadRequested = true },
            onLongClick = onLongClick,
        )
        return
    }
    val baseModifier = Modifier
        .fillMaxWidth()
        .clip(MaterialTheme.shapes.medium)
    when (media.kind) {
        RemoteCommentMediaKind.VIDEO -> Unit // Drawn above, whatever the setting says.
        RemoteCommentMediaKind.IMAGE -> RemoteImage(
            uri = media.uri,
            label = stringResource(R.string.comp_comment_image),
            // SWIPECLOSE02_THE_PICTURE_FLIES_BACK_TO_ITS_PLACE_V1
            modifier = baseModifier.viewerSource(commentViewerSourceKey(media.uri)).combinedClickable(
                onClickLabel = stringResource(R.string.comp_open_comment_image_fullscreen),
                onLongClickLabel = onLongClick?.let { stringResource(R.string.all_media_actions) },
                onLongClick = onLongClick,
                onClick = onImageClick,
            ).testTag(COMMENT_PICTURE_TEST_TAG),
            contentScale = ContentScale.Fit,
            adaptToSourceAspectRatio = true,
        )
        RemoteCommentMediaKind.GIF -> if (policy.gifsPlay) {
            RemoteGifMedia(
                uri = media.uri,
                label = stringResource(R.string.comp_comment_gif),
                playing = true,
                modifier = baseModifier
                    .then(
                        if (onLongClick != null && mediaActionsLabel != null) {
                            Modifier.longPressOnly(label = mediaActionsLabel, onLongPress = onLongClick)
                        } else {
                            Modifier
                        },
                    )
                    .testTag(COMMENT_GIF_TEST_TAG),
                contentScale = ContentScale.Fit,
                adaptToSourceAspectRatio = true,
            )
        } else {
            // A GIF does not play by itself where a video would not autoplay; a
            // tap plays and pauses it (a GIF the reader tapped to load plays).
            var playing by rememberSaveable(media.uri) { mutableStateOf(loadRequested) }
            RemoteGifMedia(
                uri = media.uri,
                label = stringResource(R.string.comp_comment_gif),
                playing = playing,
                modifier = baseModifier
                    .combinedClickable(
                        role = Role.Button,
                        onClickLabel = stringResource(if (playing) R.string.comp_gif_pause else R.string.comp_gif_play),
                        onLongClickLabel = mediaActionsLabel,
                        onLongClick = onLongClick,
                        onClick = { playing = !playing },
                    )
                    .testTag(COMMENT_GIF_TEST_TAG),
                contentScale = ContentScale.Fit,
                adaptToSourceAspectRatio = true,
                overlay = {
                    if (!playing) {
                        Surface(
                            modifier = Modifier.align(Alignment.Center),
                            shape = MaterialTheme.shapes.extraLarge,
                            color = MaterialTheme.colorScheme.scrim.copy(alpha = 0.6f),
                            contentColor = Color.White,
                        ) {
                            Icon(
                                imageVector = Symbols.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.padding(8.dp).size(28.dp),
                            )
                        }
                    }
                },
            )
        }
    }
}

internal const val COMMENT_VIDEO_TEST_TAG = "comment-video"
internal const val COMMENT_VIDEO_POSTER_TEST_TAG = "comment-video-poster"

/**
 * COMMENTVIDEO01_A_VIDEO_IN_A_COMMENT_IS_A_VIDEO_V1: a video uploaded in a comment or a text post
 * was the bare address of Reddit's player. It is its first frame with a play button and its
 * length; a tap opens the full-screen player, as a tap on the address did. Nothing plays in the
 * thread. Where pictures in comments may not load by themselves, the tile stands without the
 * frame and a tap plays the video at once.
 */
@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun CommentVideoTile(
    media: RemoteCommentMedia,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
) {
    val uriHandler = LocalUriHandler.current
    val posterUri = remember(media.uri) { uploadedRedditVideoMediaId(media.uri)?.let(::redditVideoPosterUri) }
    var durationMs by remember(posterUri) { mutableStateOf(posterUri?.let(RemoteImageLoader::videoDurationMs)) }
    val label = stringResource(R.string.comp_comment_video)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .combinedClickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.comp_play_video),
                onLongClickLabel = onLongClick?.let { stringResource(R.string.comp_media_actions) },
                onLongClick = onLongClick,
                onClick = { uriHandler.openUri(media.uri) },
            )
            .semantics { contentDescription = label }
            .testTag(COMMENT_VIDEO_TEST_TAG),
    ) {
        if (posterUri != null && LocalCommentMediaPolicy.current.loadAutomatically) {
            RemoteImage(
                uri = posterUri,
                label = "",
                modifier = Modifier.clearAndSetSemantics { testTag = COMMENT_VIDEO_POSTER_TEST_TAG },
                contentScale = ContentScale.Fit,
                adaptToSourceAspectRatio = true,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                showFittedBackdrop = true,
                onSourceAspectRatioChanged = { durationMs = RemoteImageLoader.videoDurationMs(posterUri) },
                // No frame to show: the tile still plays the video.
                failureContent = { VideoPlayBadge(Modifier.align(Alignment.Center)) },
                overlay = { VideoPlayBadge(Modifier.align(Alignment.Center)) },
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) { VideoPlayBadge() }
        }
        durationMs?.let { duration ->
            Surface(
                modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp),
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.scrim.copy(alpha = 0.68f),
                contentColor = Color.White,
            ) {
                Text(
                    text = formatVideoPlaybackTime(duration),
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

@Composable
private fun VideoPlayBadge(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.size(56.dp),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.scrim.copy(alpha = 0.68f),
        contentColor = Color.White,
    ) {
        Icon(Symbols.PlayArrowFilled, contentDescription = null, modifier = Modifier.padding(12.dp))
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun CommentMediaPlaceholder(
    gif: Boolean,
    onLoad: () -> Unit,
    onLongClick: (() -> Unit)?,
) {
    val text = stringResource(
        if (gif) R.string.comp_comment_gif_tap_to_load else R.string.comp_comment_picture_tap_to_load,
    )
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .combinedClickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.comp_load_comment_picture),
                onLongClickLabel = onLongClick?.let { stringResource(R.string.comp_media_actions) },
                onLongClick = onLongClick,
                onClick = onLoad,
            )
            .testTag(COMMENT_MEDIA_PLACEHOLDER_TEST_TAG),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (gif) Symbols.GifBox else Symbols.Image,
                contentDescription = null,
            )
            Text(text = text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/**
 * Long press only: a plain tap is left unconsumed, so it still reaches the
 * comment body around the media (tap-to-collapse). Uses the platform
 * long-press timeout; exposed to accessibility as a long-click action.
 *
 * ISSUE51_SCROLL_IS_NOT_A_LONG_PRESS_V1: waitForUpOrCancellation() also
 * returns null when the list takes the pointer for a scroll; only the
 * timeout running out is a long press (a scroll used to open the sheet and
 * stall the list).
 */
internal fun Modifier.longPressOnly(label: String, onLongPress: () -> Unit): Modifier =
    semantics {
        onLongClick(label = label) {
            onLongPress()
            true
        }
    }.pointerInput(onLongPress) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            val endedBeforeTimeout = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                waitForUpOrCancellation()
                true
            }
            if (endedBeforeTimeout == null) {
                onLongPress()
                // Swallow the rest of this gesture so the lift is not a tap.
                do {
                    val event = awaitPointerEvent()
                    event.changes.forEach { change -> change.consume() }
                } while (event.changes.any { change -> change.pressed })
            }
        }
    }
