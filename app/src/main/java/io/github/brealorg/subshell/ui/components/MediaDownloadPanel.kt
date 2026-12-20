package io.github.brealorg.subshell.ui.components

import io.github.brealorg.subshell.ui.UiText
import io.github.brealorg.subshell.ui.MediaActionFailure
import io.github.brealorg.subshell.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.brealorg.subshell.ui.error.ErrorPresentation
import io.github.brealorg.subshell.ui.error.ErrorPresentationKind
import io.github.brealorg.subshell.ui.error.ViewportErrorHostState
import io.github.brealorg.subshell.ui.symbols.Symbols

// ISSUE35_MEDIA_DOWNLOAD_V1: download progress and the saved confirmation
// are shown where the download was started (the media actions sheet, or the
// fullscreen viewer's chrome), failures in the viewport error tray. No Toast.

internal sealed interface MediaDownloadUiState {
    // REFINE03_SAVING_A_VIDEO_SHOWS_HOW_FAR_IT_IS_V1: a video's export reports a percentage.
    data class Saving(val done: Int, val total: Int, val percent: Int? = null) : MediaDownloadUiState
    data class Saved(val count: Int, val total: Int, val folder: String) : MediaDownloadUiState
}

/** How long the saved confirmation stays before the sheet closes. */
internal const val MEDIA_DOWNLOAD_SAVED_VISIBLE_MS = 1_500L

internal fun mediaDownloadTitle(state: MediaDownloadUiState): UiText = when (state) {
    is MediaDownloadUiState.Saving -> when {
        state.total > 1 -> UiText.Resource(R.string.comp_saving_n_of_total, state.done, state.total)
        state.percent != null -> UiText.Resource(R.string.media_saving_percent, state.percent)
        else -> UiText.Resource(R.string.comp_saving)
    }
    is MediaDownloadUiState.Saved -> when {
        state.total <= 1 -> UiText.Resource(R.string.comp_saved)
        state.count == state.total -> UiText.Plural(R.plurals.comp_saved_items, state.count, state.count)
        else -> UiText.Resource(R.string.comp_saved_n_of_total, state.count, state.total)
    }
}

internal fun mediaDownloadDetail(state: MediaDownloadUiState): UiText = when (state) {
    is MediaDownloadUiState.Saving -> UiText.Resource(R.string.comp_keep_open_until_done)
    is MediaDownloadUiState.Saved -> {
        val failed = state.total - state.count
        if (failed > 0) {
            UiText.Plural(R.plurals.comp_saved_in_folder_with_failures, failed, state.folder, failed)
        } else {
            UiText.Resource(R.string.comp_saved_in_folder, state.folder)
        }
    }
}

@Composable
internal fun MediaDownloadPanel(
    state: MediaDownloadUiState,
    modifier: Modifier = Modifier,
    // REFINE03_SAVING_A_VIDEO_SHOWS_HOW_FAR_IT_IS_V1: a save in progress can be cancelled.
    onCancel: (() -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 28.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            modifier = Modifier.size(72.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    if (state is MediaDownloadUiState.Saved) Symbols.CheckCircle else Symbols.Download,
                    contentDescription = null,
                    modifier = Modifier.size(32.dp),
                )
            }
        }
        Text(
            mediaDownloadTitle(state).asString(),
            // LOWUI7_NOTICES_ARE_ANNOUNCED_V1 (OCB-145)
            modifier = Modifier
                .padding(top = 18.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.titleLarge,
        )
        Text(
            mediaDownloadDetail(state).asString(),
            modifier = Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val progressModifier = Modifier
            .fillMaxWidth(0.88f)
            .padding(top = 20.dp)
            .height(6.dp)
            .clip(CircleShape)
        when (state) {
            is MediaDownloadUiState.Saving ->
                when {
                    state.total > 1 -> LinearProgressIndicator(
                        progress = { state.done.toFloat() / state.total },
                        modifier = progressModifier,
                    )
                    state.percent != null -> LinearProgressIndicator(
                        progress = { state.percent / 100f },
                        modifier = progressModifier,
                    )
                    else -> LinearProgressIndicator(modifier = progressModifier)
                }
            is MediaDownloadUiState.Saved ->
                LinearProgressIndicator(progress = { 1f }, modifier = progressModifier)
        }
        if (onCancel != null && state is MediaDownloadUiState.Saving) {
            androidx.compose.material3.TextButton(
                onClick = onCancel,
                modifier = Modifier.padding(top = 12.dp),
            ) {
                Text(stringResource(R.string.all_cancel))
            }
        }
    }
}

/** A share that is being prepared: what it is, how far it is, and Cancel. */
@Composable
internal fun MediaSharePreparingPanel(
    video: Boolean,
    percent: Int?,
    onCancel: (() -> Unit)?,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 28.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            modifier = Modifier.size(72.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ) {
            Box(
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (video) Symbols.PlayArrowFilled else Symbols.Share,
                    contentDescription = null,
                    modifier = Modifier.size(32.dp),
                )
            }
        }

        Text(
            if (video) stringResource(R.string.all_preparing_video) else stringResource(R.string.all_preparing_media),
            modifier = Modifier.padding(top = 18.dp),
            style = MaterialTheme.typography.titleLarge,
        )

        Text(
            stringResource(R.string.all_getting_it_ready_to_share),
            modifier = Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val shareProgressModifier = Modifier
            .fillMaxWidth(0.88f)
            .padding(top = 20.dp)
            .height(6.dp)
            .clip(CircleShape)
        if (percent != null) {
            LinearProgressIndicator(
                progress = { percent / 100f },
                modifier = shareProgressModifier,
            )
            Text(
                stringResource(R.string.media_progress_percent, percent),
                modifier = Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.labelLarge,
            )
        } else {
            LinearProgressIndicator(modifier = shareProgressModifier)
        }

        Text(
            if (video) stringResource(R.string.all_larger_videos_can_take_a_moment) else stringResource(R.string.all_large_files_can_take_a_moment),
            modifier = Modifier.padding(top = 10.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (onCancel != null) {
            androidx.compose.material3.TextButton(
                onClick = onCancel,
                modifier = Modifier.padding(top = 12.dp),
            ) {
                Text(stringResource(R.string.all_cancel))
            }
        }
    }
}

internal const val MEDIA_ACTION_ERROR_SCOPE = "media-actions"

/** Shows a media share/download failure in the viewport error tray. */
/** TRANSLATE14: the two media action failures every surface shows. */
internal fun ViewportErrorHostState.reportMediaShareFailure(reason: MediaActionFailure? = null) =
    reportMediaActionFailure(
        UiText.Resource(R.string.media_could_not_share),
        mediaActionFailureMessage(reason) ?: UiText.Resource(R.string.media_share_failed_detail),
    )

internal fun ViewportErrorHostState.reportMediaDownloadFailure(reason: MediaActionFailure? = null) =
    reportMediaActionFailure(
        UiText.Resource(R.string.media_could_not_download),
        mediaActionFailureMessage(reason) ?: UiText.Resource(R.string.media_download_failed_detail),
    )

/** REFINE03_A_FAILED_SAVE_OR_SHARE_SAYS_WHY_V1: the reason in words, when it is known. */
internal fun mediaActionFailureMessage(reason: MediaActionFailure?): UiText? = when (reason) {
    MediaActionFailure.TOO_LARGE -> UiText.Resource(R.string.media_failed_too_large)
    MediaActionFailure.NO_CONNECTION -> UiText.Resource(R.string.media_failed_no_connection)
    MediaActionFailure.GONE -> UiText.Resource(R.string.media_failed_gone)
    MediaActionFailure.STORAGE_FULL -> UiText.Resource(R.string.media_failed_storage_full)
    MediaActionFailure.OTHER, null -> null
}

internal fun ViewportErrorHostState.reportMediaActionFailure(title: UiText, message: UiText) {
    clear(MEDIA_ACTION_ERROR_SCOPE)
    present(
        scopeKey = MEDIA_ACTION_ERROR_SCOPE,
        presentation = ErrorPresentation(
            kind = ErrorPresentationKind.DEGRADED,
            title = title,
            message = message,
        ),
        failureDetails = null,
        onRetry = null,
    )
}
