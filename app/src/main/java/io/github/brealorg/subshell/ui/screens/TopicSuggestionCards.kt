package io.github.brealorg.subshell.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.topics.CommunityTopics
import io.github.brealorg.subshell.topics.TopicSuggestion
import io.github.brealorg.subshell.topics.TopicSuggestionAnswers
import io.github.brealorg.subshell.topics.earlierTopicSuggestions
import io.github.brealorg.subshell.topics.readMutedCommunityTexts
import io.github.brealorg.subshell.topics.readTextsForAFirstSuggestion
import io.github.brealorg.subshell.topics.topicSuggestionAlsoHides
import io.github.brealorg.subshell.topics.topicSuggestions
import io.github.brealorg.subshell.ui.ContentFilters
import io.github.brealorg.subshell.ui.UiText
import io.github.brealorg.subshell.ui.app.LocalCommunityTextReader
import io.github.brealorg.subshell.ui.error.LocalViewportErrorHostState
import io.github.brealorg.subshell.ui.noticeInfo
import io.github.brealorg.subshell.ui.symbols.Symbols

/** What the Topics page suggests from, and what a tap on Add (and its Undo) does. */
data class TopicSuggestionsInput(
    val account: String,
    val muted: List<String>,
    val onAdd: (List<String>) -> Unit,
    val onUndo: (List<String>) -> Unit,
)

internal class TopicSuggestionsShown(
    val suggestions: List<TopicSuggestion>,
    val reading: Boolean,
    /** Groups already answered that could be suggested again. */
    val earlier: Int = 0,
)

@Composable
internal fun rememberTopicSuggestions(input: TopicSuggestionsInput, topics: Set<String>): TopicSuggestionsShown {
    val reader = LocalCommunityTextReader.current
    var reading by remember { mutableStateOf(false) }
    val currentTopics by rememberUpdatedState(topics)
    // Keyed on the account: another account's mutes are read with its own sign-in.
    LaunchedEffect(input.account, input.muted, reader) {
        if (reader == null || input.muted.isEmpty()) return@LaunchedEffect
        reading = true
        try {
            readMutedCommunityTexts(input.account, input.muted, reader)
            val somethingToSuggest =
                topicSuggestions(currentTopics, input.muted, TopicSuggestionAnswers.answered).isNotEmpty()
            if (somethingToSuggest) readTextsForAFirstSuggestion(input.account, reader)
        } finally {
            reading = false
        }
    }
    val answered = TopicSuggestionAnswers.answered
    val revision = CommunityTopics.revision
    val suggestions = remember(topics, input.muted, answered, revision) {
        topicSuggestions(topics, input.muted, answered)
    }
    val earlier = remember(topics, input.muted, answered, revision) {
        earlierTopicSuggestions(topics, input.muted, answered)
    }
    return TopicSuggestionsShown(suggestions, reading, earlier)
}

/** TOPICSUGGEST01_THE_MUTES_SUGGEST_THE_TOPIC_V1: one card per group, above the reader's topics. */
internal fun LazyListScope.topicSuggestionItems(
    shown: TopicSuggestionsShown,
    input: TopicSuggestionsInput,
    filters: ContentFilters,
    joined: Set<String>,
    showNsfw: Boolean,
) {
    if (shown.suggestions.isEmpty() && !shown.reading && shown.earlier == 0) return
    item("topic-suggest-title") {
        Column {
            ContentFilterSectionTitle(stringResource(R.string.topic_suggest_title))
            if (shown.reading || shown.suggestions.isNotEmpty()) {
                SuggestionText(
                    stringResource(
                        if (shown.reading) R.string.topic_suggest_reading else R.string.topic_suggest_explanation,
                    ),
                )
            }
        }
    }
    items(shown.suggestions, key = { "topic-suggest:${it.group.name}" }) { suggestion ->
        TopicSuggestionCard(suggestion, input, filters, joined, showNsfw)
    }
    // TOPICSUGGEST02_AN_ANSWER_CAN_BE_TAKEN_BACK_V1
    if (shown.earlier > 0) {
        item("topic-suggest-earlier") {
            TextButton(onClick = TopicSuggestionAnswers::reopenAll) {
                Text(stringResource(R.string.topic_suggest_earlier, shown.earlier))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TopicSuggestionCard(
    suggestion: TopicSuggestion,
    input: TopicSuggestionsInput,
    filters: ContentFilters,
    joined: Set<String>,
    showNsfw: Boolean,
) {
    val notices = LocalViewportErrorHostState.current
    val group = suggestion.group
    var leftOut by rememberSaveable(group) { mutableStateOf(emptyList<String>()) }
    var allWords by rememberSaveable(group) { mutableStateOf(false) }
    val chosen = suggestion.words.filterNot { it in leftOut }
    val revision = CommunityTopics.revision
    val alsoHides = remember(chosen, input.muted, filters.topics, filters.topicExceptions, joined, showNsfw, revision) {
        topicSuggestionAlsoHides(chosen, input.muted, filters.topics, filters.topicExceptions, joined, showNsfw)
    }
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(group.titleRes),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            if (suggestion.mutedMatches > 0) {
                SuggestionText(
                    pluralStringResource(
                        R.plurals.topic_suggest_muted_matches,
                        suggestion.mutedMatches,
                        suggestion.mutedMatches,
                    ),
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val shownWords = if (allWords || suggestion.words.size <= WORDS_SHOWN + 1) {
                    suggestion.words
                } else {
                    suggestion.words.take(WORDS_SHOWN)
                }
                shownWords.forEach { word ->
                    val selected = word !in leftOut
                    FilterChip(
                        selected = selected,
                        onClick = { leftOut = if (selected) leftOut + word else leftOut - word },
                        label = { Text(word) },
                        leadingIcon = if (selected) {
                            { Icon(Symbols.Check, contentDescription = null, Modifier.size(FilterChipDefaults.IconSize)) }
                        } else {
                            null
                        },
                    )
                }
                if (shownWords.size < suggestion.words.size) {
                    AssistChip(
                        onClick = { allWords = true },
                        label = {
                            Text(stringResource(R.string.topic_suggest_more_words, suggestion.words.size - shownWords.size))
                        },
                    )
                }
            }
            SuggestionText(
                if (alsoHides.isEmpty()) {
                    stringResource(R.string.topic_suggest_also_hides_none)
                } else {
                    stringResource(
                        R.string.topic_suggest_also_hides,
                        alsoHides.take(COMMUNITIES_SHOWN).joinToString(", ") { "r/$it" } +
                            if (alsoHides.size > COMMUNITIES_SHOWN) " … (${alsoHides.size})" else "",
                    )
                },
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.End),
                modifier = Modifier.fillMaxWidth(),
            ) {
                TextButton(onClick = { TopicSuggestionAnswers.answer(group, refused = true) }) {
                    Text(stringResource(R.string.topic_suggest_dismiss))
                }
                FilledTonalButton(
                    enabled = chosen.isNotEmpty(),
                    onClick = {
                        input.onAdd(chosen)
                        val previous = TopicSuggestionAnswers.answered[group]
                        TopicSuggestionAnswers.answer(group, refused = false)
                        notices.noticeInfo(
                            title = UiText.Resource(R.string.topic_suggest_added, UiText.Resource(group.titleRes)),
                            message = UiText.Resource(R.string.topic_suggest_added_message),
                            action = UiText.Resource(R.string.scr_undo),
                        ) {
                            input.onUndo(chosen)
                            TopicSuggestionAnswers.undo(group, previous)
                        }
                    },
                ) {
                    Text(stringResource(R.string.topic_suggest_add))
                }
            }
        }
    }
}

@Composable
private fun SuggestionText(text: String) = Text(
    text,
    style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
)

private const val WORDS_SHOWN = 8
private const val COMMUNITIES_SHOWN = 6
