package io.github.brealorg.subshell.ui.screens

import io.github.brealorg.subshell.ui.components.reportMediaActionFailure
import io.github.brealorg.subshell.ui.UiText
import io.github.brealorg.subshell.ui.noticeInfo
import io.github.brealorg.subshell.ui.downloadGalleryItems
import io.github.brealorg.subshell.bestEffort
import io.github.brealorg.subshell.model.feedImageUri
import io.github.brealorg.subshell.ui.components.rememberFeedImageTargetWidthPx
import io.github.brealorg.subshell.R
import androidx.compose.ui.res.stringResource
import android.content.pm.ActivityInfo
import io.github.brealorg.subshell.media.findActivity
import androidx.compose.ui.semantics.onClick
import io.github.brealorg.subshell.ui.app.rememberPredictiveRouteBackState
import io.github.brealorg.subshell.ui.app.PredictiveRouteBackHandler
import io.github.brealorg.subshell.ui.components.commentMediaStableName
import io.github.brealorg.subshell.ui.components.mediaLabelShown
import io.github.brealorg.subshell.ui.components.mediaPostTitleShown
import io.github.brealorg.subshell.ui.components.rememberAccessibleAutoHideMillis
import io.github.brealorg.subshell.ui.downloadRemoteMedia
import io.github.brealorg.subshell.ui.mediaActionScope
import io.github.brealorg.subshell.ui.shareRemoteMedia
import androidx.compose.runtime.Stable
import io.github.brealorg.subshell.ui.symbols.Symbols
import kotlinx.coroutines.launch
import io.github.brealorg.subshell.ui.error.LocalViewportErrorHostState
import io.github.brealorg.subshell.ui.components.reportMediaDownloadFailure
import io.github.brealorg.subshell.ui.components.reportMediaShareFailure
import io.github.brealorg.subshell.ui.components.MEDIA_DOWNLOAD_SAVED_VISIBLE_MS
import io.github.brealorg.subshell.ui.components.MediaDownloadUiState
import io.github.brealorg.subshell.ui.mediaDownloadFolder
import io.github.brealorg.subshell.ui.sharePostMedia
import io.github.brealorg.subshell.ui.downloadPostMedia
import io.github.brealorg.subshell.ui.PostMediaActionTarget
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.CircularProgressIndicator
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import io.github.brealorg.subshell.model.GalleryItem
import io.github.brealorg.subshell.model.MediaFormat
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import io.github.brealorg.subshell.ui.FullscreenCaptionMode
import io.github.brealorg.subshell.ui.MediaCaptionMode
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.ViewerControlsHide
import io.github.brealorg.subshell.ui.components.GifMedia
import io.github.brealorg.subshell.ui.components.GalleryMetadataBelow
import io.github.brealorg.subshell.ui.components.GalleryMetadataOverlay
import io.github.brealorg.subshell.ui.components.LocalVideoPlayer
import io.github.brealorg.subshell.ui.components.RemoteGifMedia
import io.github.brealorg.subshell.ui.components.RemoteImage
import io.github.brealorg.subshell.ui.components.RemoteMedia
import io.github.brealorg.subshell.ui.components.VideoPlayerPresentation
import io.github.brealorg.subshell.ui.components.VideoMediaActions
import io.github.brealorg.subshell.ui.components.mediaResource
import kotlinx.coroutines.delay
import io.github.brealorg.subshell.ui.components.InlineProgressIndicator
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.TextButton
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import io.github.brealorg.subshell.media.LocalVideoPlaybackCoordinator
import io.github.brealorg.subshell.ui.error.ViewportErrorHostState

@Composable
fun MediaViewerScreen(
    post: Post,
    state: SubshellState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // ISSUE27_PREDICTIVE_MEDIA_BACK_V1: see PredictiveMediaBack.kt. The viewer
    // closes on commit through the same onBack; playback and ownership are
    // untouched (only drawing changes during the gesture).
    val viewerBack = rememberPredictiveRouteBackState()
    var overviewOpen by rememberSaveable(post.id) { mutableStateOf(false) }
    val toggleControlsLabel = stringResource(R.string.scr_show_or_hide_controls)
    val swipeDown = rememberSwipeDownToCloseState()
    // SWIPECLOSE02_THE_PICTURE_FLIES_BACK_TO_ITS_PLACE_V1: every way out flies the media home.
    val mediaAspect = viewerContentAspect(post)
    val close = rememberViewerClose(swipeDown, state.motionReduced, onBack, mediaAspect)
    PredictiveRouteBackHandler(
        enabled = !overviewOpen,
        state = viewerBack,
        onBack = viewerBack.closeWith(swipeDown, state.motionReduced, close),
    )
    // LOWUI5_VIEWER_BACK_SEEN_AT_START_AND_END_V1 (OCB-226): the gesture's
    // progress changes every frame; the controls only need started/ended.
    val viewerBackInProgress by remember(viewerBack, swipeDown) {
        derivedStateOf { viewerBack.gestureInProgress() || swipeDown.moved }
    }

    if (post.kind == PostKind.VIDEO) {
        var controlsVisible by remember(post.id) { mutableStateOf(true) }
        var fullscreenPlaybackPositionMs by rememberSaveable(post.id) { mutableLongStateOf(0L) }
        FullscreenSystemBars(controlsVisible = controlsVisible)
        val videoContext = LocalContext.current
        val videoActivity = remember(videoContext) { videoContext.findActivity() }
        // VIDEO11_FULLSCREEN_VIDEO_SHARES_AND_DOWNLOADS_V1 (audit): the same share and
        // download as the image viewer (a video is exported to MP4).
        val videoTarget = PostMediaActionTarget(post = post, galleryItem = null)
        // VIDEO11_ROTATE_FOR_WIDE_VIDEOS_V1 (audit B5, setting off by default).
        if (fullscreenRotatesToLandscape(state.videoRotateFullscreen, post.videoWidth, post.videoHeight)) {
            DisposableEffect(videoActivity) {
                val previous = videoActivity?.requestedOrientation
                videoActivity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                onDispose {
                    if (previous != null) videoActivity.requestedOrientation = previous
                }
            }
        }
        val tabletopVideoHeight = rememberTabletopVideoHeight(videoActivity)
        // SWIPECLOSE01: a finger that drifts while it holds for 2x does not close.
        val holdingSpeed = LocalVideoPlaybackCoordinator.current.holdingDoubleSpeed
        Box(modifier.fillMaxSize().predictiveMediaBackdrop(viewerBack, state.motionReduced, swipeDown)) {
            LocalVideoPlayer(
                post = post,
                state = state,
                presentation = VideoPlayerPresentation.FULLSCREEN,
                onExitFullscreen = close,
                onControlsVisibilityChanged = { controlsVisible = it },
                initialPlaybackPositionMs = fullscreenPlaybackPositionMs.takeIf { it > 0L },
                onPlaybackPositionChanged = { fullscreenPlaybackPositionMs = it },
                mediaActions = VideoMediaActions(
                    share = { onProgress -> sharePostMedia(videoContext, videoTarget, onProgress) },
                    download = { onProgress -> downloadPostMedia(videoContext, videoTarget, onProgress) },
                ),
                tabletopVideoHeight = tabletopVideoHeight,
                modifier = Modifier
                    .fillMaxSize()
                    .predictiveMediaContent(viewerBack, state.motionReduced)
                    .swipeDownToClose(swipeDown, state.motionReduced, onBack, enabled = !holdingSpeed, contentAspect = mediaAspect),
            )
        }
        return
    }

    var controlsVisible by remember(post.id) { mutableStateOf(true) }
    FullscreenSystemBars(controlsVisible = controlsVisible || overviewOpen)
    // ISSUE35_MEDIA_DOWNLOAD_V1: share and download the media on screen (the
    // current gallery item) from the chrome; progress and the saved tick show
    // on the button, failures in the viewport error tray.
    val mediaActionContext = LocalContext.current
    val viewerActions = remember(post.id) { MediaViewerActionState() }
    ViewerControlsAutoHide(
        key = post.id,
        hide = state.viewerControlsHide,
        waiting = controlsVisible && !overviewOpen && !viewerActions.busy && !viewerActions.downloadMenuOpen,
        onHide = { controlsVisible = false },
    )
    val toggleControls = { controlsVisible = !controlsVisible }
    var bottomChromeHeight by remember(post.id) { mutableStateOf(0.dp) }
    val uriHandler = LocalUriHandler.current
    val viewerTarget = PostMediaActionTarget(
        post = post,
        galleryItem = if (post.kind == PostKind.GALLERY) {
            post.gallery.getOrNull(state.selectedMediaIndex)
        } else {
            null
        },
    )
    val viewerHasMedia = post.kind == PostKind.IMAGE ||
        post.kind == PostKind.GIF ||
        (post.kind == PostKind.GALLERY && viewerTarget.galleryItem != null)

    val downloadGalleryItem: suspend (GalleryItem) -> io.github.brealorg.subshell.ui.MediaActionResult<String> =
        { item -> downloadPostMedia(mediaActionContext, PostMediaActionTarget(post, item)) }
    if (overviewOpen && post.kind == PostKind.GALLERY) {
        val errorHost = LocalViewportErrorHostState.current
        GalleryOverview(
            title = mediaPostTitleShown(post),
            items = post.gallery,
            currentIndex = state.selectedMediaIndex,
            downloadLabel = viewerActions.downloadLabel(stringResource(R.string.feed_download_all, post.gallery.size)),
            downloadEnabled = !viewerActions.busy,
            reduceMotion = state.motionReduced,
            onDownloadAll = { viewerActions.saveAll(post.gallery, downloadGalleryItem, errorHost) },
            onOpen = { index ->
                state.updateMediaIndex(post.id, index)
                controlsVisible = true
                overviewOpen = false
            },
            onBack = {
                controlsVisible = true
                overviewOpen = false
            },
            modifier = modifier,
        )
        return
    }

    Box(modifier.fillMaxSize().predictiveMediaBackdrop(viewerBack, state.motionReduced, swipeDown)) {
        // LOWUI7_AUTO_HIDE_FOLLOWS_THE_ACCESSIBILITY_TIMEOUT_V1 (OCB-318): the
        // hidden chrome can be brought back without a tap on the picture.
        Box(
            Modifier
                .fillMaxSize()
                .predictiveMediaContent(viewerBack, state.motionReduced)
                .swipeDownToClose(swipeDown, state.motionReduced, onBack, contentAspect = mediaAspect)
                .semantics { onClick(label = toggleControlsLabel) { toggleControls(); true } },
        ) {
            when (post.kind) {
                PostKind.IMAGE -> ZoomableImage(post, onTap = toggleControls)
                // REFINE02_A_GIF_ZOOMS_AS_A_PICTURE_DOES_V1: pinch and double tap, as for pictures.
                PostKind.GIF -> {
                    val gifUri = post.remoteImageUri
                    var gifAspectRatio by remember(post.id) { mutableStateOf<Float?>(null) }
                    ZoomableContent(
                        key = "gif-${post.id}",
                        contentAspectRatio = gifAspectRatio,
                        onTap = toggleControls,
                    ) {
                        if (gifUri != null) {
                            RemoteGifMedia(
                                uri = gifUri,
                                label = mediaLabelShown(post.mediaLabel),
                                playing = true,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Fit,
                                aspectRatio = null,
                                containerColor = Color.Transparent,
                                onSourceAspectRatioChanged = { gifAspectRatio = it },
                            )
                        } else {
                            GifMedia(
                                asset = post.mediaAsset,
                                label = mediaLabelShown(post.mediaLabel),
                                playing = true,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
                PostKind.GALLERY -> GalleryViewer(
                    post = post,
                    state = state,
                    controlsVisible = controlsVisible,
                    bottomChromeHeight = bottomChromeHeight,
                    onTap = toggleControls,
                )
                else -> Text(
                    stringResource(R.string.scr_this_post_has_no_full_screen),
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    color = Color.White,
                )
            }
        }
        FullscreenMediaTopChrome(
            visible = controlsVisible && !viewerBackInProgress,
            title = mediaPostTitleShown(post),
            supportingText = if (post.kind == PostKind.GALLERY) {
                "${state.selectedMediaIndex + 1} / ${post.gallery.size}"
            } else {
                // LINKLABEL01: a link's label is its whole address; show it short.
                // REFINE05_THE_VIEWER_SHOWS_THE_MEDIA_LABEL_TRANSLATED_V1: "Image"/"GIF" are stored codes.
                io.github.brealorg.subshell.ui.components.mediaLabelShown(
                    io.github.brealorg.subshell.model.UrlCleaner.cardLabel(post.mediaLabel),
                )
            },
            onBack = close,
            modifier = Modifier.align(Alignment.TopCenter),
        )
        if (viewerHasMedia) {
            FullscreenMediaBottomChrome(
                visible = controlsVisible && !viewerBackInProgress,
                onHeightChanged = { bottomChromeHeight = it },
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                MediaViewerActionButtons(
                    state = viewerActions,
                    share = { sharePostMedia(mediaActionContext, viewerTarget) },
                    download = { downloadPostMedia(mediaActionContext, viewerTarget) },
                    galleryItems = if (post.kind == PostKind.GALLERY) post.gallery else emptyList(),
                    downloadItem = downloadGalleryItem,
                    onShowAll = { overviewOpen = true },
                )
            }
        }
    }
}

internal fun fullscreenRotatesToLandscape(enabled: Boolean, width: Int?, height: Int?): Boolean =
    enabled && width != null && height != null && width > height

/**
 * VIDEO11_TABLETOP_SPLITS_PICTURE_AND_CONTROLS_V1: in tabletop posture (half
 * open, horizontal fold) the picture ends at the fold; null otherwise.
 */
@Composable
private fun rememberTabletopVideoHeight(activity: android.app.Activity?): androidx.compose.ui.unit.Dp? {
    val density = androidx.compose.ui.platform.LocalDensity.current
    var foldTopPx by remember(activity) { mutableStateOf<Int?>(null) }
    LaunchedEffect(activity) {
        if (activity == null) return@LaunchedEffect
        androidx.window.layout.WindowInfoTracker.getOrCreate(activity)
            .windowLayoutInfo(activity)
            .collect { info -> foldTopPx = tabletopFoldTopPx(info.displayFeatures) }
    }
    return foldTopPx?.let { with(density) { it.toDp() } }
}

internal fun tabletopFoldTopPx(features: List<androidx.window.layout.DisplayFeature>): Int? =
    features.filterIsInstance<androidx.window.layout.FoldingFeature>()
        .firstOrNull { fold ->
            fold.state == androidx.window.layout.FoldingFeature.State.HALF_OPENED &&
                fold.orientation == androidx.window.layout.FoldingFeature.Orientation.HORIZONTAL
        }
        ?.bounds
        ?.top

@Stable
private class MediaViewerActionState {
    var sharing by mutableStateOf(false)
    var download by mutableStateOf<MediaDownloadUiState?>(null)
    var downloadMenuOpen by mutableStateOf(false)
    val busy: Boolean get() = sharing || download != null
}

/** Hides the viewer's controls after the chosen time; the system's longer "Time to take action" wins. */
@Composable
private fun ViewerControlsAutoHide(key: Any, hide: ViewerControlsHide, waiting: Boolean, onHide: () -> Unit) {
    val chosenMillis = hide.millis ?: return
    val millis = rememberAccessibleAutoHideMillis(chosenMillis)
    val currentOnHide by rememberUpdatedState(onHide)
    LaunchedEffect(key, waiting, millis) {
        if (waiting) {
            delay(millis)
            currentOnHide()
        }
    }
}

/**
 * Share and Download under the picture; progress and the saved tick show on the button.
 * VIEWER01_ONE_DOWNLOAD_BUTTON_ASKS_IN_A_GALLERY_V1 (owner 2026-12-18): a gallery asks "this
 * picture or all" in a menu; the old Download all icon read as "show all pictures".
 */
@Composable
private fun MediaViewerActionButtons(
    state: MediaViewerActionState,
    share: suspend () -> io.github.brealorg.subshell.ui.MediaActionResult<Unit>,
    download: suspend () -> io.github.brealorg.subshell.ui.MediaActionResult<String>,
    galleryItems: List<GalleryItem> = emptyList(),
    downloadItem: suspend (GalleryItem) -> io.github.brealorg.subshell.ui.MediaActionResult<String> = { download() },
    onShowAll: () -> Unit = {},
) {
    val errorHost = LocalViewportErrorHostState.current
    FullscreenChromeAction(
        icon = Symbols.Share,
        label = stringResource(R.string.feed_share),
        busy = state.sharing,
        enabled = !state.busy,
        onClick = {
            state.sharing = true
            mediaActionScope.launch {
                val shared = share()
                state.sharing = false
                (shared as? io.github.brealorg.subshell.ui.MediaActionResult.Failed)?.let { failed ->
                    errorHost?.reportMediaShareFailure(failed.reason)
                }
            }
        },
    )
    val progress = state.download
    val saved = progress is MediaDownloadUiState.Saved
    val severalItems = galleryItems.size > 1
    Box {
        FullscreenChromeAction(
            icon = if (saved) Symbols.Check else Symbols.Download,
            label = state.downloadLabel(stringResource(R.string.all_download)),
            busy = progress is MediaDownloadUiState.Saving,
            enabled = !state.busy,
            onClick = {
                if (severalItems) state.downloadMenuOpen = true else state.saveOne(download, errorHost)
            },
        )
        if (severalItems) {
            DropdownMenu(expanded = state.downloadMenuOpen, onDismissRequest = { state.downloadMenuOpen = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.viewer_download_this)) },
                    onClick = {
                        state.downloadMenuOpen = false
                        state.saveOne(download, errorHost)
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.feed_download_all, galleryItems.size)) },
                    onClick = {
                        state.downloadMenuOpen = false
                        state.saveAll(galleryItems, downloadItem, errorHost)
                    },
                )
            }
        }
    }
    if (severalItems) {
        FullscreenChromeAction(
            icon = Symbols.GridView,
            label = stringResource(R.string.viewer_all_pictures),
            busy = false,
            enabled = true,
            onClick = onShowAll,
        )
    }
}

/** The download button's text: how far several have come, that it is saved, or [idle]. */
@Composable
private fun MediaViewerActionState.downloadLabel(idle: String): String =
    when (val progress = download) {
        is MediaDownloadUiState.Saved -> stringResource(R.string.all_saved)
        is MediaDownloadUiState.Saving -> if (progress.total > 1) "${progress.done} / ${progress.total}" else idle
        null -> idle
    }

private fun MediaViewerActionState.saveOne(
    save: suspend () -> io.github.brealorg.subshell.ui.MediaActionResult<String>,
    errorHost: ViewportErrorHostState?,
) {
    download = MediaDownloadUiState.Saving(done = 0, total = 1)
    mediaActionScope.launch {
        when (val saved = save()) {
            is io.github.brealorg.subshell.ui.MediaActionResult.Done -> {
                download = MediaDownloadUiState.Saved(
                    count = 1,
                    total = 1,
                    folder = mediaDownloadFolder(saved.value),
                )
                delay(MEDIA_DOWNLOAD_SAVED_VISIBLE_MS)
            }
            is io.github.brealorg.subshell.ui.MediaActionResult.Failed ->
                errorHost?.reportMediaDownloadFailure(saved.reason)
        }
        download = null
    }
}

/**
 * REFINE02_THE_GALLERY_VIEWER_DOWNLOADS_ALL_V1: the feed's media sheet had Download all, the viewer
 * only the picture shown. Saved in the same scope as the sheet's, so leaving the viewer does not stop it.
 */
private fun MediaViewerActionState.saveAll(
    items: List<GalleryItem>,
    save: suspend (GalleryItem) -> io.github.brealorg.subshell.ui.MediaActionResult<String>,
    errorHost: ViewportErrorHostState?,
) {
    download = MediaDownloadUiState.Saving(done = 0, total = items.size)
    mediaActionScope.launch {
        val result = downloadGalleryItems(
            items = items,
            download = save,
            onProgress = { done, total -> download = MediaDownloadUiState.Saving(done, total) },
        )
        val firstSaved = result.savedPaths.firstOrNull()
        if (firstSaved != null) {
            errorHost.noticeInfo(
                UiText.Resource(R.string.all_saved),
                UiText.Resource(R.string.viewer_saved_of, result.savedPaths.size, items.size, mediaDownloadFolder(firstSaved)),
            )
            download = MediaDownloadUiState.Saved(
                count = result.savedPaths.size,
                total = items.size,
                folder = mediaDownloadFolder(firstSaved),
            )
            delay(MEDIA_DOWNLOAD_SAVED_VISIBLE_MS)
        } else {
            errorHost?.reportMediaActionFailure(
                title = UiText.Resource(R.string.media_could_not_download),
                message = io.github.brealorg.subshell.ui.components.mediaActionFailureMessage(result.failure)
                    ?: UiText.Plural(R.plurals.gallery_none_saved, items.size, items.size),
            )
        }
        download = null
    }
}

/** An M3 text button with its icon above the label, showing progress in the icon's place while [busy]. */
@Composable
private fun FullscreenChromeAction(
    icon: ImageVector,
    label: String,
    busy: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.textButtonColors(
            contentColor = Color.White,
            disabledContentColor = Color.White.copy(alpha = if (busy) 1f else 0.6f),
        ),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                if (busy) InlineProgressIndicator() else Icon(icon, contentDescription = null)
            }
            Text(label, maxLines = 1)
        }
    }
}

// ISSUE19_INLINE_COMMENT_IMAGE_FULLSCREEN_V1
@Composable
fun CommentMediaViewerScreen(
    uri: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    reduceMotion: Boolean = false,
    controlsHide: ViewerControlsHide = ViewerControlsHide.AFTER_2_5_SECONDS,
) {
    // ISSUE27_PREDICTIVE_MEDIA_BACK_V1 (see MediaViewerScreen).
    val viewerBack = rememberPredictiveRouteBackState()
    val toggleControlsLabel = stringResource(R.string.scr_show_or_hide_controls)
    val swipeDown = rememberSwipeDownToCloseState()
    // SWIPECLOSE02_THE_PICTURE_FLIES_BACK_TO_ITS_PLACE_V1 (see MediaViewerScreen). Back flies with the
    // picture's own shape, as the swipe does (review 2026-12-22).
    var sourceAspectRatio by remember(uri) { mutableStateOf<Float?>(null) }
    val close = rememberViewerClose(swipeDown, reduceMotion, onBack, sourceAspectRatio)
    PredictiveRouteBackHandler(
        enabled = true,
        state = viewerBack,
        onBack = viewerBack.closeWith(swipeDown, reduceMotion, close),
    )
    // LOWUI5_VIEWER_BACK_SEEN_AT_START_AND_END_V1 (OCB-226): the gesture's
    // progress changes every frame; the controls only need started/ended.
    val viewerBackInProgress by remember(viewerBack, swipeDown) {
        derivedStateOf { viewerBack.gestureInProgress() || swipeDown.moved }
    }

    var controlsVisible by remember(uri) { mutableStateOf(true) }
    FullscreenSystemBars(controlsVisible = controlsVisible)
    // ISSUE35_COMMENT_MEDIA_ACTIONS_V1: share and save the comment image too.
    val mediaActionContext = LocalContext.current
    val viewerActions = remember(uri) { MediaViewerActionState() }
    val commentMediaName = remember(uri) { commentMediaStableName(uri) }
    ViewerControlsAutoHide(
        key = uri,
        hide = controlsHide,
        waiting = controlsVisible && !viewerActions.busy && !viewerActions.downloadMenuOpen,
        onHide = { controlsVisible = false },
    )
    val toggleControls = { controlsVisible = !controlsVisible }
    Box(
        modifier = modifier
            .fillMaxSize()
            .predictiveMediaBackdrop(viewerBack, reduceMotion, swipeDown),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .predictiveMediaContent(viewerBack, reduceMotion)
                .swipeDownToClose(swipeDown, reduceMotion, onBack, contentAspect = sourceAspectRatio)
                .semantics { onClick(label = toggleControlsLabel) { toggleControls(); true } },
        ) {
            ZoomableContent(
                key = "comment-media-$uri",
                contentAspectRatio = sourceAspectRatio,
                onTap = toggleControls,
            ) {
                RemoteImage(
                    uri = uri,
                    label = stringResource(R.string.scr_comment_image),
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                    aspectRatio = null,
                    containerColor = Color.Transparent,
                    onSourceAspectRatioChanged = { sourceAspectRatio = it },
                )
            }
        }

        FullscreenMediaTopChrome(
            visible = controlsVisible && !viewerBackInProgress,
            title = stringResource(R.string.scr_comment_image),
            supportingText = null,
            onBack = close,
            modifier = Modifier.align(Alignment.TopCenter),
        )
        FullscreenMediaBottomChrome(
            visible = controlsVisible && !viewerBackInProgress,
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            MediaViewerActionButtons(
                state = viewerActions,
                share = { shareRemoteMedia(mediaActionContext, uri, MediaFormat.IMAGE, commentMediaName) },
                download = { downloadRemoteMedia(mediaActionContext, uri, MediaFormat.IMAGE, commentMediaName) },
            )
        }
    }
}

// ISSUE19_SHARED_M3_FULLSCREEN_CHROME_V1
@Composable
private fun FullscreenMediaTopChrome(
    visible: Boolean,
    title: String,
    supportingText: String?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val safeDrawingPadding = WindowInsets.safeDrawing.asPaddingValues()
    val layoutDirection = LocalLayoutDirection.current

    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        // Dark behind all of the text, then out: a picture as tall as the screen lies under it.
                        0f to MaterialTheme.colorScheme.scrim.copy(alpha = 0.82f),
                        0.7f to MaterialTheme.colorScheme.scrim.copy(alpha = 0.7f),
                        1f to Color.Transparent,
                    ),
                )
                .padding(bottom = 40.dp),
        ) {
            androidx.compose.foundation.layout.Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = safeDrawingPadding.calculateStartPadding(layoutDirection),
                        top = safeDrawingPadding.calculateTopPadding(),
                        end = safeDrawingPadding.calculateEndPadding(layoutDirection),
                    )
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onBack,
                    colors = IconButtonDefaults.iconButtonColors(contentColor = Color.White),
                ) {
                    Icon(
                        Symbols.ArrowBack,
                        contentDescription = stringResource(R.string.scr_back),
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 8.dp),
                ) {
                    Text(
                        title,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    supportingText?.takeIf(String::isNotBlank)?.let { value ->
                        Text(
                            value,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = Color.White.copy(alpha = 0.82f),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }
    }
}

/**
 * VIEWER01_TITLE_ABOVE_ACTIONS_BELOW_V1 (owner 2026-12-18): as in Google Photos, the title has the
 * top to itself (it had a third of the width between four buttons) and the actions sit below.
 * [onHeightChanged] reports the height above the system bar, so a gallery caption can stay clear.
 */
@Composable
private fun FullscreenMediaBottomChrome(
    visible: Boolean,
    modifier: Modifier = Modifier,
    onHeightChanged: (Dp) -> Unit = {},
    actions: @Composable RowScope.() -> Unit,
) {
    val safeDrawingPadding = WindowInsets.safeDrawing.asPaddingValues()
    val layoutDirection = LocalLayoutDirection.current
    val density = LocalDensity.current
    var height by remember { mutableStateOf(0.dp) }
    val errorHost = LocalViewportErrorHostState.current
    DisposableEffect(errorHost, visible, height) {
        errorHost?.bottomClearance = if (visible) height else 0.dp
        onDispose { errorHost?.bottomClearance = 0.dp }
    }
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.3f to MaterialTheme.colorScheme.scrim.copy(alpha = 0.7f),
                        1f to MaterialTheme.colorScheme.scrim.copy(alpha = 0.82f),
                    ),
                )
                .padding(
                    start = safeDrawingPadding.calculateStartPadding(layoutDirection),
                    end = safeDrawingPadding.calculateEndPadding(layoutDirection),
                    bottom = safeDrawingPadding.calculateBottomPadding(),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier
                    .onSizeChanged {
                        height = with(density) { it.height.toDp() }
                        onHeightChanged(height)
                    }
                    .padding(top = 32.dp, bottom = 8.dp)
                    .widthIn(max = 480.dp)
                    .fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
                content = actions,
            )
        }
    }
}

@Composable
private fun FullscreenSystemBars(controlsVisible: Boolean) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val orientation = configuration.orientation
    val windowSize = LocalWindowInfo.current.containerSize
    val view = LocalView.current
    val activity = remember(context) { context.findActivity() }

    DisposableEffect(activity, view) {
        val window = activity?.window
        if (window == null) {
            onDispose { }
        } else {
            val controller = WindowCompat.getInsetsController(window, view)
            val previousBehavior = controller.systemBarsBehavior
            val previousLightStatusBars = controller.isAppearanceLightStatusBars
            val previousLightNavigationBars = controller.isAppearanceLightNavigationBars
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.isAppearanceLightStatusBars = false
            controller.isAppearanceLightNavigationBars = false
            onDispose {
                controller.show(WindowInsetsCompat.Type.systemBars())
                controller.systemBarsBehavior = previousBehavior
                controller.isAppearanceLightStatusBars = previousLightStatusBars
                controller.isAppearanceLightNavigationBars = previousLightNavigationBars
            }
        }
    }

    LaunchedEffect(
        activity,
        view,
        controlsVisible,
        orientation,
        windowSize,
    ) {
        val window = activity?.window ?: return@LaunchedEffect
        val controller = WindowCompat.getInsetsController(window, view)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
        if (controlsVisible) {
            controller.show(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
    }
}

@Composable
private fun GalleryViewer(
    post: Post,
    state: SubshellState,
    controlsVisible: Boolean,
    bottomChromeHeight: Dp,
    onTap: () -> Unit,
) {
    val pagerState = rememberPagerState(
        initialPage = state.selectedMediaIndex.coerceIn(0, (post.gallery.size - 1).coerceAtLeast(0)),
        pageCount = { post.gallery.size },
    )
    val uriHandler = LocalUriHandler.current
    val safeBottomPadding = WindowInsets.safeDrawing
        .asPaddingValues()
        .calculateBottomPadding()
    val metadataVisible =
        state.fullscreenCaptionMode == FullscreenCaptionMode.ALWAYS_VISIBLE ||
            controlsVisible
    var currentPageZoomed by remember(post.id) { mutableStateOf(false) }

    LaunchedEffect(pagerState.currentPage) {
        currentPageZoomed = false
        state.updateMediaIndex(post.id, pagerState.currentPage)
    }

    HorizontalPager(
        state = pagerState,
        modifier = Modifier.fillMaxSize(),
        userScrollEnabled = !currentPageZoomed,
    ) { page ->
        GalleryViewerPage(
            item = post.gallery[page],
            playing = pagerState.currentPage == page,
            captionMode = state.mediaCaptionMode,
            metadataVisible = metadataVisible,
            // Below media keeps the room in both states, so the picture does not change size on a tap.
            captionBottomPadding = safeBottomPadding +
                if (controlsVisible || state.mediaCaptionMode == MediaCaptionMode.BELOW_MEDIA) {
                    bottomChromeHeight
                } else {
                    16.dp
                },
            onTap = onTap,
            onZoomChanged = { zoomed ->
                if (pagerState.currentPage == page) {
                    currentPageZoomed = zoomed
                }
            },
            onOpenLink = { url ->
                bestEffort { uriHandler.openUri(url) }
            },
        )
    }
}

@Composable
private fun GalleryViewerPage(
    item: GalleryItem,
    playing: Boolean,
    captionMode: MediaCaptionMode,
    metadataVisible: Boolean,
    captionBottomPadding: Dp,
    onTap: () -> Unit,
    onZoomChanged: (Boolean) -> Unit,
    onOpenLink: (String) -> Unit,
) {
    val hasCaption = item.caption.isNotBlank()
    val hasLink = item.outboundUrl.isNotBlank()
    val hasMetadata = hasCaption || hasLink
    val showCaption = captionMode != MediaCaptionMode.HIDDEN
    val showMetadata =
        metadataVisible &&
            hasMetadata &&
            (showCaption || hasLink)

    if (captionMode == MediaCaptionMode.BELOW_MEDIA) {
        Column(Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                GalleryViewerMedia(
                    item = item,
                    playing = playing,
                    onTap = onTap,
                    onZoomChanged = onZoomChanged,
                )
            }
            if (showMetadata) {
                GalleryMetadataBelow(
                    item = item,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = 16.dp,
                            end = 16.dp,
                            top = 8.dp,
                            bottom = captionBottomPadding,
                        ),
                    onOpenLink = onOpenLink,
                )
            }
        }
        return
    }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        GalleryViewerMedia(
            item = item,
            playing = playing,
            onTap = onTap,
            onZoomChanged = onZoomChanged,
        )
        if (showMetadata) {
            GalleryMetadataOverlay(
                item = item,
                showCaption = showCaption,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(
                        start = 16.dp,
                        end = 16.dp,
                        bottom = captionBottomPadding,
                    ),
                onOpenLink = onOpenLink,
            )
        }
    }
}

@Composable
private fun GalleryViewerMedia(
    item: GalleryItem,
    playing: Boolean,
    onTap: () -> Unit,
    onZoomChanged: (Boolean) -> Unit,
) {
    val imageUri = item.remoteImageUri
    when {
        item.format == MediaFormat.IMAGE && item.localMediaUri != null -> {
            var sourceAspectRatio by remember(item.id) { mutableStateOf<Float?>(null) }
            ZoomableContent(
                key = "gallery-local-${item.id}",
                contentAspectRatio = sourceAspectRatio,
                onTap = onTap,
                onZoomChanged = onZoomChanged,
            ) {
                io.github.brealorg.subshell.ui.components.LocalUriMedia(
                    uri = item.localMediaUri,
                    mimeType = item.localMediaMimeType,
                    contentDescription = mediaLabelShown(item.label),
                    modifier = Modifier.fillMaxSize(),
                    onSourceAspectRatioChanged = { sourceAspectRatio = it },
                )
            }
        }

        (item.format == MediaFormat.IMAGE || item.format == MediaFormat.GIF) && imageUri != null -> {
            var sourceAspectRatio by remember(item.id) { mutableStateOf<Float?>(null) }
            ZoomableContent(
                key = "gallery-remote-${item.id}",
                contentAspectRatio = sourceAspectRatio,
                onTap = onTap,
                onZoomChanged = onZoomChanged,
            ) {
                RemoteMedia(
                    uri = imageUri,
                    label = mediaLabelShown(item.label),
                    format = item.format,
                    playing = playing,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                    aspectRatio = null,
                    adaptToExactSourceAspectRatio = true,
                    containerColor = Color.Transparent,
                    onSourceAspectRatioChanged = { sourceAspectRatio = it },
                    // ISSUE312_FEED_IMAGES_USE_REDDITS_SCALED_COPIES_V1: the
                    // original first; offline, the feed copy that was saved.
                    fallbackUri = item.feedImageUri(rememberFeedImageTargetWidthPx()),
                )
            }
        }

        item.format == MediaFormat.IMAGE -> {
            ZoomableAsset(
                asset = item.asset,
                label = mediaLabelShown(item.label),
                onTap = onTap,
                onZoomChanged = onZoomChanged,
            )
        }

        item.localMediaUri != null -> {
            io.github.brealorg.subshell.ui.components.LocalUriMedia(
                uri = item.localMediaUri,
                mimeType = item.localMediaMimeType,
                contentDescription = mediaLabelShown(item.label),
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(item.id) {
                        detectTapGestures(onTap = { onTap() })
                    },
            )
        }

        imageUri != null -> {
            RemoteMedia(
                uri = imageUri,
                label = mediaLabelShown(item.label),
                format = item.format,
                playing = playing,
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(item.id) {
                        detectTapGestures(onTap = { onTap() })
                    },
                contentScale = ContentScale.Fit,
                aspectRatio = null,
                adaptToExactSourceAspectRatio = true,
                containerColor = Color.Transparent,
            )
        }

        item.format == MediaFormat.GIF -> GifMedia(
            asset = item.asset,
            label = mediaLabelShown(item.label),
            playing = playing,
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(item.id) {
                    detectTapGestures(onTap = { onTap() })
                },
        )

        else -> {
            val resource = mediaResource(item.asset) ?: return
            Image(
                painter = painterResource(resource),
                contentDescription = mediaLabelShown(item.label),
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(item.id) {
                        detectTapGestures(onTap = { onTap() })
                    },
            )
        }
    }
}

@Composable
private fun ZoomableImage(post: Post, onTap: () -> Unit) {
    val imageUri = post.remoteImageUri
    if (imageUri != null) {
        var sourceAspectRatio by remember(post.id) { mutableStateOf<Float?>(null) }
        ZoomableContent(
            key = "post-${post.id}",
            contentAspectRatio = sourceAspectRatio,
            onTap = onTap,
        ) {
            RemoteImage(
                uri = imageUri,
                label = mediaLabelShown(post.mediaLabel),
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
                aspectRatio = null,
                containerColor = Color.Transparent,
                onSourceAspectRatioChanged = { sourceAspectRatio = it },
                // ISSUE312_FEED_IMAGES_USE_REDDITS_SCALED_COPIES_V1: the
                // original first; offline, the feed copy that was saved.
                fallbackUri = post.feedImageUri(rememberFeedImageTargetWidthPx()),
            )
        }
    } else {
        ZoomableAsset(post.mediaAsset, mediaLabelShown(post.mediaLabel), onTap)
    }
}

@Composable
private fun ZoomableAsset(
    asset: io.github.brealorg.subshell.model.MediaAsset?,
    label: String,
    onTap: () -> Unit,
    onZoomChanged: (Boolean) -> Unit = {},
) {
    val resource = mediaResource(asset) ?: return
    val painter = painterResource(resource)
    val intrinsicSize = painter.intrinsicSize
    val sourceAspectRatio = if (
        intrinsicSize.width > 0f && intrinsicSize.height > 0f
    ) {
        intrinsicSize.width / intrinsicSize.height
    } else {
        null
    }
    ZoomableContent(
        key = asset,
        contentAspectRatio = sourceAspectRatio,
        onTap = onTap,
        onZoomChanged = onZoomChanged,
    ) {
        Image(
            painter = painter,
            contentDescription = label,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun ZoomableContent(
    key: Any?,
    contentAspectRatio: Float? = null,
    onTap: () -> Unit,
    onZoomChanged: (Boolean) -> Unit = {},
    content: @Composable BoxScope.() -> Unit,
) {
    var scale by remember(key) { mutableFloatStateOf(1f) }
    var translation by remember(key) { mutableStateOf(Offset.Zero) }
    var viewportSize by remember(key) { mutableStateOf(Size.Zero) }
    val transformState = rememberTransformableState { centroid, zoomChange, panChange, _ ->
        val oldScale = scale
        val newScale = (oldScale * zoomChange).coerceIn(1f, 5f)
        val center = viewportSize.center
        val focus = (centroid.takeIf { it.isSpecified } ?: center) - center
        val scaleRatio = if (oldScale > 0f) newScale / oldScale else 1f
        val nextTranslation = if (newScale <= 1.001f) {
            Offset.Zero
        } else {
            translation + focus * (1f - scaleRatio) + panChange
        }
        scale = newScale
        translation = clampZoomTranslation(
            nextTranslation,
            newScale,
            viewportSize,
            contentAspectRatio,
        )
    }

    LaunchedEffect(scale, contentAspectRatio) {
        translation = clampZoomTranslation(
            translation,
            scale,
            viewportSize,
            contentAspectRatio,
        )
        onZoomChanged(scale > 1.01f)
    }
    DisposableEffect(key) {
        onDispose { onZoomChanged(false) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { size ->
                viewportSize = size.toSize()
                translation = clampZoomTranslation(
                    translation,
                    scale,
                    viewportSize,
                    contentAspectRatio,
                )
            }
            .transformable(
                state = transformState,
                canPan = { fullscreenZoomCanPan(scale) },
            )
            .pointerInput(key) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = { tapCentroid ->
                        if (scale > 1.01f) {
                            scale = 1f
                            translation = Offset.Zero
                        } else {
                            val newScale = 2.5f
                            val center = viewportSize.center
                            val focus = (tapCentroid.takeIf { it.isSpecified } ?: center) - center
                            scale = newScale
                            translation = clampZoomTranslation(
                                focus * (1f - newScale),
                                newScale,
                                viewportSize,
                                contentAspectRatio,
                            )
                        }
                    },
                )
            },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationX = translation.x
                    translationY = translation.y
                    scaleX = scale
                    scaleY = scale
                    transformOrigin = TransformOrigin.Center
                },
            content = content,
        )
    }
}

internal fun fullscreenZoomCanPan(scale: Float): Boolean =
    scale > FULLSCREEN_ZOOM_PAN_THRESHOLD

internal fun fittedZoomContentSize(
    viewportSize: Size,
    contentAspectRatio: Float?,
): Size {
    if (
        viewportSize.width <= 0f ||
        viewportSize.height <= 0f ||
        contentAspectRatio == null ||
        contentAspectRatio <= 0f
    ) {
        return viewportSize
    }
    val viewportAspectRatio = viewportSize.width / viewportSize.height
    return if (contentAspectRatio >= viewportAspectRatio) {
        Size(
            width = viewportSize.width,
            height = viewportSize.width / contentAspectRatio,
        )
    } else {
        Size(
            width = viewportSize.height * contentAspectRatio,
            height = viewportSize.height,
        )
    }
}

internal fun clampZoomTranslation(
    translation: Offset,
    scale: Float,
    viewportSize: Size,
    contentAspectRatio: Float? = null,
): Offset {
    if (scale <= 1.001f || viewportSize.width <= 0f || viewportSize.height <= 0f) {
        return Offset.Zero
    }
    val fittedSize = fittedZoomContentSize(viewportSize, contentAspectRatio)
    val maxX = ((fittedSize.width * scale - viewportSize.width) / 2f).coerceAtLeast(0f)
    val maxY = ((fittedSize.height * scale - viewportSize.height) / 2f).coerceAtLeast(0f)
    return Offset(
        x = translation.x.coerceIn(-maxX, maxX),
        y = translation.y.coerceIn(-maxY, maxY),
    )
}

private const val FULLSCREEN_ZOOM_PAN_THRESHOLD = 1.01f
