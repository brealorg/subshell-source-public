package io.github.brealorg.subshell.ui.components

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.data.RepositoryQueryKey
import io.github.brealorg.subshell.data.account.CustomFeedSummary
import io.github.brealorg.subshell.offline.OfflineChoices
import io.github.brealorg.subshell.offline.OfflineChoicesStore
import io.github.brealorg.subshell.offline.OfflineCopiesShown
import io.github.brealorg.subshell.offline.OfflineCopyShown
import io.github.brealorg.subshell.offline.OfflineSourceKind
import io.github.brealorg.subshell.ui.symbols.Symbols
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** OFFLINENIGHT04: the offline copy [feed] shows just now, or null. */
@Composable
internal fun offlineCopyShownFor(
    feed: RepositoryQueryKey,
    account: String? = null,
    sourceKey: String? = null,
): OfflineCopyShown? {
    val shown by OfflineCopiesShown.shown.collectAsStateWithLifecycle()
    val chosen by OfflineCopiesShown.chosen.collectAsStateWithLifecycle()
    val opened = if (account != null && sourceKey != null) chosen[OfflineCopiesShown.chosenKey(account, sourceKey)] else null
    return opened ?: shown[feed.value]
}

/** Takes the list to the top once, when the copy takes the place of the feed's posts. */
@Composable
internal fun StartOfflineCopyAtTheTop(feed: RepositoryQueryKey, copy: OfflineCopyShown?, listState: LazyListState) {
    LaunchedEffect(feed, copy) {
        if (copy != null && OfflineCopiesShown.startsAtTheTop(feed, copy)) listState.scrollToItem(0)
    }
}

/** Over the posts of a feed Reddit could not be reached for: that this is a copy, and how old. */
@Composable
internal fun OfflineCopyRow(copy: OfflineCopyShown, modifier: Modifier = Modifier, onShowLatest: (() -> Unit)? = null) {
    val savedAt = offlineTimeLabel(LocalContext.current, copy.savedAtEpochMillis)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Symbols.CloudOff, contentDescription = null)
            Column(Modifier.padding(start = 16.dp)) {
                Text(
                    stringResource(if (copy.chosen) R.string.offline_copy_chosen_title else R.string.offline_copy_title),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    stringResource(if (copy.afterTheFeed) R.string.offline_copy_follows else R.string.offline_copy_saved, savedAt),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (copy.chosen && onShowLatest != null) {
                androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                androidx.compose.material3.TextButton(onClick = onShowLatest) {
                    Text(stringResource(R.string.offline_copy_show_latest))
                }
            }
        }
    }
}

/** A custom feed with an offline copy: [feed] carries only its path and name. */
internal data class OfflineSavedCustomFeed(val feed: CustomFeedSummary, val savedAtEpochMillis: Long)

/**
 * OFFLINENIGHT06_A_SAVED_CUSTOM_FEED_OPENS_WITHOUT_ITS_LIST_V1 (found on the Pixel 11): the list of
 * custom feeds lives in memory and is read from Reddit, so an app started without a connection had
 * no way to the copy of a custom feed. The custom feeds the account saved are listed from its choices.
 */
internal fun offlineSavedCustomFeeds(choices: OfflineChoices?): List<OfflineSavedCustomFeed> =
    choices?.sources.orEmpty()
        .filter { source -> source.kind == OfflineSourceKind.CUSTOM_FEED }
        .mapNotNull { source ->
            source.savedAtEpochMillis?.let { savedAt ->
                OfflineSavedCustomFeed(
                    CustomFeedSummary(
                        path = source.id,
                        displayName = source.label.ifBlank { source.id },
                        description = "",
                        visibility = "",
                        subredditNames = emptyList(),
                    ),
                    savedAt,
                )
            }
        }

/** The custom feeds [accountStableId] has a copy of, read off the main thread. */
@Composable
internal fun rememberOfflineSavedCustomFeeds(accountStableId: String): List<OfflineSavedCustomFeed> {
    val context = LocalContext.current.applicationContext
    val revision by OfflineChoicesStore.revision.collectAsStateWithLifecycle()
    val saved by produceState(emptyList<OfflineSavedCustomFeed>(), context, accountStableId, revision) {
        value = if (accountStableId.isBlank()) {
            emptyList()
        } else {
            withContext(Dispatchers.IO) { offlineSavedCustomFeeds(OfflineChoicesStore(context).readOrNull(accountStableId)) }
        }
    }
    return saved
}

/** "today 03:12", "yesterday 03:12" or the date, in the app's language and the phone's clock. */
internal fun offlineTimeLabel(
    context: Context,
    epochMillis: Long,
    today: LocalDate = LocalDate.now(),
    zone: ZoneId = ZoneId.systemDefault(),
): String {
    val locale = context.resources.configuration.locales[0]
    val time = Instant.ofEpochMilli(epochMillis).atZone(zone)
    val pattern = if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm a"
    val clock = time.format(DateTimeFormatter.ofPattern(pattern, locale))
    return when (time.toLocalDate()) {
        today -> context.getString(R.string.offline_time_today, clock)
        today.minusDays(1) -> context.getString(R.string.offline_time_yesterday, clock)
        else -> context.getString(
            R.string.offline_time_date,
            time.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)),
            clock,
        )
    }
}
