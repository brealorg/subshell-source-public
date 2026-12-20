package io.github.brealorg.subshell.ui.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.topics.CommunityTextReader
import io.github.brealorg.subshell.topics.topicGroupToOfferAfterMute
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.UiText
import io.github.brealorg.subshell.ui.error.ViewportErrorHostState
import io.github.brealorg.subshell.ui.noticeInfo

/** Reads muted communities' texts for the Topics page; null in previews and without a runtime. */
internal val LocalCommunityTextReader = staticCompositionLocalOf<CommunityTextReader?> { null }

/**
 * TOPICSUGGEST01_A_MUTE_OFFERS_THE_TOPIC_ONCE_V1: when a mute makes a pattern, the tray says so
 * and leads to the Topics page. Once per group, ever.
 */
@Composable
internal fun TopicSuggestionAfterMute(
    state: SubshellState,
    noticeHost: ViewportErrorHostState?,
    onOpenSettings: () -> Unit,
) {
    val muted = state.communityMutedNow
    LaunchedEffect(muted) {
        val community = muted ?: return@LaunchedEffect
        state.communityMutedNow = null
        val suggestion = topicGroupToOfferAfterMute(
            community = community,
            topics = state.contentFilters.topics,
            muted = state.lastingMutedCommunityNames(),
        ) ?: return@LaunchedEffect
        noticeHost.noticeInfo(
            title = UiText.Resource(R.string.topic_offer_title, UiText.Resource(suggestion.group.titleRes)),
            message = UiText.Plural(R.plurals.topic_offer_message, suggestion.mutedMatches, suggestion.mutedMatches),
            action = UiText.Resource(R.string.topic_offer_action),
        ) {
            state.topicsPageRequested = true
            onOpenSettings()
        }
    }
}
