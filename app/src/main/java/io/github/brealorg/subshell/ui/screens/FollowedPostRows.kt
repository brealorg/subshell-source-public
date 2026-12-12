package io.github.brealorg.subshell.ui.screens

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
    val place = post.community.takeIf(String::isNotBlank)?.let(::postPlaceLabel)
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
            OutlinedButton(
                onClick = { state.unfollowPost(post.postId) },
                enabled = state.postFollowControlEnabled(post.postId),
                contentPadding = PaddingValues(horizontal = 14.dp),
            ) { Text(stringResource(R.string.profile_unfollow)) }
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
