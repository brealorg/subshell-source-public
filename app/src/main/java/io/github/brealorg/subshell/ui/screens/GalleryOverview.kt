package io.github.brealorg.subshell.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.model.GalleryItem
import io.github.brealorg.subshell.model.feedImageUri
import io.github.brealorg.subshell.ui.app.PredictiveRouteBackHandler
import io.github.brealorg.subshell.ui.app.predictiveRouteBack
import io.github.brealorg.subshell.ui.app.rememberPredictiveRouteBackState
import io.github.brealorg.subshell.ui.components.GalleryTile
import io.github.brealorg.subshell.ui.components.RemoteMedia
import io.github.brealorg.subshell.ui.components.galleryPageKey
import io.github.brealorg.subshell.ui.components.mediaLabelShown
import io.github.brealorg.subshell.ui.symbols.Symbols

/**
 * VIEWER02_ALL_PICTURES_OF_A_GALLERY_V1 (owner 2026-12-18): every picture of a gallery in a grid.
 * A tap opens that picture in the viewer; Back returns to the one the reader came from, which is
 * marked. The tiles load Reddit's scaled copies, not the originals.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GalleryOverview(
    title: String,
    items: List<GalleryItem>,
    currentIndex: Int,
    downloadLabel: String,
    downloadEnabled: Boolean,
    reduceMotion: Boolean,
    onDownloadAll: () -> Unit,
    onOpen: (Int) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val back = rememberPredictiveRouteBackState()
    PredictiveRouteBackHandler(enabled = true, state = back, onBack = onBack)
    val gridState = rememberLazyGridState(initialFirstVisibleItemIndex = currentIndex.coerceAtLeast(0))
    val safePadding = WindowInsets.safeDrawing.asPaddingValues()
    val layoutDirection = LocalLayoutDirection.current
    val tileWidthPx = with(LocalDensity.current) { GALLERY_OVERVIEW_TILE.roundToPx() }

    Column(
        modifier
            .fillMaxSize()
            .predictiveRouteBack(back, Color.Black, reduceMotion)
            .background(Color.Black),
    ) {
        TopAppBar(
            title = {
                Column {
                    Text(
                        pluralStringResource(R.plurals.viewer_picture_count, items.size, items.size),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = Color.White.copy(alpha = 0.82f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Symbols.ArrowBack, contentDescription = stringResource(R.string.scr_back))
                }
            },
            actions = {
                TextButton(
                    onClick = onDownloadAll,
                    enabled = downloadEnabled,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = Color.White,
                        disabledContentColor = Color.White.copy(alpha = 0.82f),
                    ),
                ) { Text(downloadLabel, maxLines = 1) }
            },
            windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top),
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = Color.Black,
                scrolledContainerColor = Color.Black,
                navigationIconContentColor = Color.White,
                titleContentColor = Color.White,
                actionIconContentColor = Color.White,
            ),
        )
        LazyVerticalGrid(
            columns = GridCells.Adaptive(GALLERY_OVERVIEW_TILE),
            modifier = Modifier.fillMaxSize(),
            state = gridState,
            contentPadding = PaddingValues(
                start = safePadding.calculateStartPadding(layoutDirection) + 4.dp,
                top = 4.dp,
                end = safePadding.calculateEndPadding(layoutDirection) + 4.dp,
                bottom = safePadding.calculateBottomPadding() + 4.dp,
            ),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            itemsIndexed(items, key = { index, item -> galleryPageKey(item.id, index) }) { index, item ->
                GalleryOverviewTile(
                    item = item,
                    tileWidthPx = tileWidthPx,
                    description = stringResource(R.string.feed_open_image_of_full_screen, index + 1, items.size),
                    current = index == currentIndex,
                    onClick = { onOpen(index) },
                )
            }
        }
    }
}

@Composable
private fun GalleryOverviewTile(
    item: GalleryItem,
    tileWidthPx: Int,
    description: String,
    current: Boolean,
    onClick: () -> Unit,
) {
    val shape = MaterialTheme.shapes.small
    val uri = item.feedImageUri(tileWidthPx)
    Box(
        Modifier
            .aspectRatio(1f)
            .clip(shape)
            .clickable(onClick = onClick)
            .semantics {
                contentDescription = description
                selected = current
            },
    ) {
        // The tile speaks as one button; the picture's own label would be read a second time.
        Box(Modifier.fillMaxSize().clearAndSetSemantics {}) {
            if (item.localMediaUri == null && uri != null) {
                RemoteMedia(
                    uri = uri,
                    label = mediaLabelShown(item.label),
                    format = item.format,
                    playing = false,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    aspectRatio = null,
                    containerColor = Color.Transparent,
                    fallbackUri = item.remoteImageUri,
                )
            } else {
                GalleryTile(item = item, playing = false, modifier = Modifier.fillMaxSize())
            }
        }
        if (current) {
            Box(Modifier.fillMaxSize().border(3.dp, MaterialTheme.colorScheme.primary, shape))
        }
    }
}

/** Three columns on a phone, more on a wider window. */
private val GALLERY_OVERVIEW_TILE = 112.dp
