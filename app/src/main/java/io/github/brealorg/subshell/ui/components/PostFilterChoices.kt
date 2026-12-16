package io.github.brealorg.subshell.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import io.github.brealorg.subshell.ui.ContentFilterReason
import io.github.brealorg.subshell.ui.ContentFilterType
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.UiText
import io.github.brealorg.subshell.ui.error.LocalViewportErrorHostState
import io.github.brealorg.subshell.ui.normalizeContentFilterValue
import io.github.brealorg.subshell.ui.noticeInfo
import io.github.brealorg.subshell.ui.symbols.Symbols

/**
 * REFINE03_A_SHOWN_FILTERED_POST_SAYS_WHICH_FILTER_V1: a feed whose "N hidden by your filters"
 * row was opened with Show provides why each such post would be hidden; the card says so above
 * itself. Null (the default) everywhere else, so no other card changes.
 */
internal val LocalRevealedFilterReason = staticCompositionLocalOf<((Post) -> UiText?)?> { null }

/** The words for one content filter rule ("u/name", "r/name", a domain, a flair, a word). */
internal fun contentFilterReasonText(state: SubshellState, reason: ContentFilterReason): UiText {
    val rule: UiText = when (reason.type) {
        ContentFilterType.USER -> UiText.Plain("u/${reason.value}")
        ContentFilterType.COMMUNITY -> UiText.Plain(state.subredditLabel(reason.value))
        ContentFilterType.DOMAIN -> UiText.Plain(reason.value)
        ContentFilterType.FLAIR -> UiText.Resource(R.string.filter_reason_flair_value, reason.value)
        ContentFilterType.WORD -> UiText.Resource(R.string.filter_reason_word_value, reason.value)
    }
    val scoped = reason.community?.let { community ->
        UiText.Resource(R.string.filter_reason_in_community, rule, state.subredditLabel(community))
    } ?: rule
    return UiText.Resource(R.string.filter_reason_shown, scoped)
}

@Composable
internal fun FilterReasonLine(text: UiText, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Symbols.FilterAlt,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text.asString(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** REFINE03_THE_POST_MENU_FILTERS_ITS_AUTHOR_DOMAIN_OR_FLAIR_V1: what "Filter…" offers for [post]. */
// `shown` is the value as the post writes it; filters match without case, so `value` is stored lower case.
internal data class PostFilterChoice(val type: ContentFilterType, val value: String, val shown: String = value)

internal fun postFilterChoices(post: Post): List<PostFilterChoice> = buildList {
    val author = normalizeContentFilterValue(ContentFilterType.USER, post.author)
    if (author.isNotEmpty() && !author.equals("[deleted]", ignoreCase = true)) add(PostFilterChoice(ContentFilterType.USER, author, post.author.trim().removePrefix("u/")))
    // Only a link post's domain is the reader's to filter; a picture or video is Reddit's own host.
    if (post.kind == PostKind.LINK) {
        val domain = post.domain?.let { normalizeContentFilterValue(ContentFilterType.DOMAIN, it) }.orEmpty()
        if (domain.isNotEmpty() && !domain.startsWith("self.")) add(PostFilterChoice(ContentFilterType.DOMAIN, domain))
    }
    val flair = post.flair?.let(::redditFlairFallbackText)?.trim().orEmpty()
    if (flair.isNotEmpty()) add(PostFilterChoice(ContentFilterType.FLAIR, flair))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PostFilterSheet(
    post: Post,
    state: SubshellState,
    onDismiss: () -> Unit,
) {
    val notices = LocalViewportErrorHostState.current
    val choices = postFilterChoices(post)
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Text(
            stringResource(R.string.filter_sheet_title),
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            stringResource(R.string.filter_sheet_description),
            modifier = Modifier.padding(horizontal = 24.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        choices.forEach { choice ->
            val label = when (choice.type) {
                ContentFilterType.USER -> stringResource(R.string.filter_sheet_posts_by, "u/${choice.shown}")
                ContentFilterType.DOMAIN -> stringResource(R.string.filter_sheet_links_to, choice.shown)
                else -> stringResource(R.string.filter_sheet_posts_with_flair, choice.shown)
            }
            ListItem(
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                content = { Text(label) },
                leadingContent = {
                    Icon(
                        when (choice.type) {
                            ContentFilterType.USER -> Symbols.Person
                            ContentFilterType.DOMAIN -> Symbols.Link
                            else -> Symbols.FilterAlt
                        },
                        contentDescription = null,
                    )
                },
                modifier = Modifier.clickable {
                    onDismiss()
                    // Content filters are the device's, not an account's: Undo needs no account check.
                    val alreadyThere = choice.value.let { normalizeContentFilterValue(choice.type, it) } in
                        state.contentFilters.entries(choice.type)
                    state.addContentFilter(choice.type, choice.value)
                    if (alreadyThere) return@clickable
                    notices.noticeInfo(
                        UiText.Resource(R.string.filter_sheet_added),
                        UiText.Plain(label),
                        UiText.Resource(R.string.comp_undo),
                    ) { state.removeContentFilter(choice.type, choice.value) }
                },
            )
        }
        Spacer(Modifier.height(18.dp))
    }
}

/**
 * Why [post] would be hidden in a feed whose filtered posts are shown: a content filter rule, or,
 * where [feedFilters] (All and Popular in Home), the topic filter or the account filter.
 */
internal fun revealedFilterReason(
    state: SubshellState,
    post: Post,
    onCommunityPage: String? = null,
    feedFilters: Boolean = false,
): UiText? {
    state.contentFilters.reasonFor(post, onCommunityPage)?.let { return contentFilterReasonText(state, it.asWrittenIn(post)) }
    if (!feedFilters) return null
    val filters = state.contentFilters
    if (io.github.brealorg.subshell.topics.CommunityTopics.hides(post.community, filters.topics, filters.topicExceptions)) {
        return UiText.Resource(R.string.filter_reason_topic)
    }
    if (io.github.brealorg.subshell.accountfilter.AccountFilterFacts.hides(post)) return UiText.Resource(R.string.filter_reason_account)
    return null
}

/** The rule's value as this post writes it (a name or flair keeps its case), when it is the post's own. */
internal fun ContentFilterReason.asWrittenIn(post: Post): ContentFilterReason {
    val written = postFilterChoices(post).firstOrNull { it.type == type && it.value.equals(value, ignoreCase = true) }
    return if (written != null) copy(value = written.shown) else this
}
