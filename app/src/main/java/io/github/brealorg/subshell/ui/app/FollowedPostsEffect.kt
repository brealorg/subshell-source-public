package io.github.brealorg.subshell.ui.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.communityposts.CommunityPostNotificationCenter
import io.github.brealorg.subshell.communityposts.FollowedPost
import io.github.brealorg.subshell.communityposts.FollowedPostStop
import io.github.brealorg.subshell.communityposts.FollowedPostStore
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.UiText
import io.github.brealorg.subshell.ui.error.ViewportErrorHostState
import io.github.brealorg.subshell.ui.noticeInfo
import io.github.brealorg.subshell.update.androidAllowsNotifications
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * FOLLOWTHREAD01_A_FOLLOWED_POST_IS_KEPT_ON_THE_PHONE_V1: the active account's followed posts, read
 * again whenever the store changes or the app comes back. A follow made now says where its new
 * comments show, and asks for Android's notification permission when that is missing (Android
 * itself stops showing the question once the reader has refused it twice).
 */
@Composable
internal fun FollowedPostsEffect(state: SubshellState, notices: ViewportErrorHostState?) {
    val context = LocalContext.current
    val account = state.activeAccountId
    val authenticated = state.activeAccountIsAuthenticated
    val revision by FollowedPostStore.revision.collectAsStateWithLifecycle()
    var resumes by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumes += 1 }
    // REFINE02_A_FOLLOW_SAYS_ACTIVITY_ONLY_WHEN_ANDROID_SHOWS_NOTHING_V1: the notice promised a
    // notification that Android would not show (refused, or off for Subshell).
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted || !androidAllowsNotifications(context)) {
            notices.noticeInfo(
                UiText.Resource(R.string.followed_post_notice_title),
                UiText.Resource(R.string.followed_post_notice_activity_only),
            )
        }
    }
    var known by remember(account) { mutableStateOf<List<FollowedPost>?>(null) }
    LaunchedEffect(account, authenticated, revision, resumes) {
        val posts = if (!authenticated) {
            emptyList()
        } else {
            withContext(Dispatchers.IO) { runCatching { FollowedPostStore(context).posts(account) }.getOrDefault(emptyList()) }
        }
        val before = known
        known = posts
        state.noteFollowedPosts(account, posts)
        if (before == null || newlyFollowed(before, posts) == null) return@LaunchedEffect
        val pushedOut = posts.firstOrNull { post ->
            post.stopped == FollowedPostStop.LIMIT && before.any { it.postId == post.postId && it.checked }
        }
        val permissionMissing = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        // Asked below: the answer says "Activity only" if it is a no.
        val notifies = state.notifyFollowedPosts && (permissionMissing || androidAllowsNotifications(context))
        notices.noticeInfo(
            UiText.Resource(R.string.followed_post_notice_title),
            when {
                pushedOut != null ->
                    UiText.Resource(R.string.followed_post_notice_limit, FollowedPostStore.MAX_CHECKED_POSTS, pushedOut.title)
                notifies -> UiText.Resource(R.string.followed_post_notice_detail)
                else -> UiText.Resource(R.string.followed_post_notice_activity_only)
            },
        )
        if (state.notifyFollowedPosts && permissionMissing) {
            CommunityPostNotificationCenter.ensureFollowedChannel(context)
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

/** The post a change of the list started following, if it did. */
internal fun newlyFollowed(before: List<FollowedPost>, after: List<FollowedPost>): FollowedPost? =
    after.firstOrNull { post -> post.checked && before.none { it.postId == post.postId && it.checked } }
