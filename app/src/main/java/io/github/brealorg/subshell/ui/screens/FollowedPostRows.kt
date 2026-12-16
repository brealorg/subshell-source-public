package io.github.brealorg.subshell.ui.screens

import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import io.github.brealorg.subshell.ui.symbols.Symbols
import io.github.brealorg.subshell.communityposts.followPostAgain
import io.github.brealorg.subshell.communityposts.canFollowAgain
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.communityposts.FollowedPost
import io.github.brealorg.subshell.communityposts.FollowedPostStop
import io.github.brealorg.subshell.communityposts.FollowedPostStore
import io.github.brealorg.subshell.communityposts.postPlaceLabel
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.components.ListCard

/**
 * FOLLOWTHREAD01_FOLLOWED_POSTS_ARE_LISTED_V1: the posts followed on this phone, above the people, in
 * You › Library › Following. A post subshell stopped checking says why.
 */
internal fun LazyListScope.followedPostItems(state: SubshellState) {
    val posts = state.followedPosts
    if (posts.isEmpty()) return
    item("followed-posts-heading") { FollowingHeading(stringResource(R.string.followed_posts)) }
    items(posts, key = { "followed-post-${it.postId}" }) { post -> FollowedPostRow(state, post) }
    item("followed-people-heading") { FollowingHeading(stringResource(R.string.followed_people)) }
}

@Composable
private fun FollowingHeading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp).semantics { heading() },
    )
}

@Composable
private fun FollowedPostRow(state: SubshellState, post: FollowedPost) {
    val uriHandler = LocalUriHandler.current
    val place = post.community.takeIf(String::isNotBlank)?.let(state::subredditLabel)
    val reason = post.stopped?.let { followedPostStopLabel(it) }
    ListCard(
        headline = when {
            post.nsfw && !state.showNsfwPosts -> stringResource(R.string.notif_community_nsfw_post_title_hidden)
            post.title.isBlank() -> stringResource(R.string.notif_community_post_without_title)
            else -> post.title
        },
        supporting = listOfNotNull(place, reason).joinToString(" · ").ifEmpty { null },
        onClick = {
            val path = post.permalink?.takeIf { it.startsWith("/") } ?: "/comments/${post.postId}/"
            uriHandler.openUri("https://www.reddit.com$path")
        },
        shape = MaterialTheme.shapes.large,
        headlineMaxLines = 2,
        supportingMaxLines = 2,
        trailing = {
            if (post.stopped.canFollowAgain()) {
                // REFINE02_A_STOPPED_POST_CAN_BE_FOLLOWED_AGAIN_V1: it still said only Unfollow.
                val context = LocalContext.current
                val scope = rememberCoroutineScope()
                var menu by remember(post.postId) { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { menu = true }) {
                        Icon(Symbols.MoreVert, contentDescription = stringResource(R.string.followed_post_options, place ?: post.title))
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.followed_post_follow_again)) },
                            onClick = {
                                menu = false
                                val account = state.activeAccountId
                                scope.launch(Dispatchers.IO) { followPostAgain(context.applicationContext, account, post.postId) }
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.profile_unfollow)) },
                            enabled = state.postFollowControlEnabled(post.postId),
                            onClick = {
                                menu = false
                                state.unfollowPost(post.postId)
                            },
                        )
                    }
                }
            } else {
                OutlinedButton(
                    onClick = { state.unfollowPost(post.postId) },
                    enabled = state.postFollowControlEnabled(post.postId),
                    contentPadding = PaddingValues(horizontal = 14.dp),
                ) { Text(stringResource(R.string.profile_unfollow)) }
            }
        },
    )
}

@Composable
internal fun followedPostStopLabel(stop: FollowedPostStop): String = when (stop) {
    FollowedPostStop.LOCKED -> stringResource(R.string.followed_post_stopped_locked)
    FollowedPostStop.ARCHIVED -> stringResource(R.string.followed_post_stopped_archived)
    FollowedPostStop.REMOVED -> stringResource(R.string.followed_post_stopped_removed)
    FollowedPostStop.QUIET -> stringResource(R.string.followed_post_stopped_quiet)
    FollowedPostStop.LIMIT -> stringResource(R.string.followed_post_stopped_limit, FollowedPostStore.MAX_CHECKED_POSTS)
}
