package io.github.brealorg.subshell.communityposts

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.github.brealorg.subshell.MainActivity
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.applock.AppLockSettingsStore
import io.github.brealorg.subshell.applock.hidesNotificationContent
import io.github.brealorg.subshell.bestEffort
import io.github.brealorg.subshell.data.auth.CommunityComment
import io.github.brealorg.subshell.data.privateprefs.SealedKeysPreferences
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.ui.SubredditLabelStyle
import io.github.brealorg.subshell.ui.communityLabelIn
import io.github.brealorg.subshell.ui.hiddenCommunityNamesPreferenceKey
import io.github.brealorg.subshell.widget.widgetLabelStyle

internal const val COMMUNITY_POSTS_NOTIFICATION_CHANNEL_ID = "subshell_community_posts"
internal const val COMMUNITY_COMMENTS_NOTIFICATION_CHANNEL_ID = "subshell_community_comments"
internal const val POST_MENTIONS_NOTIFICATION_CHANNEL_ID = "subshell_post_mentions"
internal const val FOLLOWED_POSTS_NOTIFICATION_CHANNEL_ID = "subshell_followed_posts"

/** What one new-post notification says; NSFW posts and hidden content say less. */
internal data class CommunityPostNotificationText(val title: String, val text: String)

// ISSUE239_NSFW_POSTS_ARE_NOTIFIED_WITHOUT_THEIR_TITLE_V1 (owner): the lock
// screen may be seen by others. ISSUE38_APP_LOCK_V1: "Hide notification
// content" says no more than the lock-screen version.
// ISSUE316_A_NOTIFICATION_SAYS_WHAT_IT_IS_V1: the title names the kind and the
// community ("New post in r/x"), so a post title that reads like a status line
// ("Thumbnail not available") is never taken for a message from the app.
internal fun communityPostNotificationText(
    resources: Resources,
    communityName: String,
    post: Post,
    hideContent: Boolean,
    style: SubredditLabelStyle = SubredditLabelStyle.MODERN,
): CommunityPostNotificationText {
    if (hideContent) {
        return CommunityPostNotificationText(title = APP_NAME, text = resources.getString(R.string.notif_community_new_posts))
    }
    val title = resources.getString(R.string.notif_community_new_post_in, postPlaceLabel(communityName, style))
    return when {
        post.nsfw -> CommunityPostNotificationText(title, resources.getString(R.string.notif_community_nsfw_post_title_hidden))
        else -> CommunityPostNotificationText(
            title,
            post.title.trim().ifBlank { resources.getString(R.string.notif_community_post_without_title) },
        )
    }
}

/** The post's Reddit link, opened in Subshell like any shared Reddit link. */
internal fun communityPostLink(communityName: String, post: Post): String {
    val permalink = post.permalink?.trim()?.takeIf { it.startsWith("/r/", ignoreCase = true) }
    return "https://www.reddit.com" + (permalink ?: "/r/$communityName/comments/${post.id.removePrefix("t3_")}/")
}

// ISSUE239_NEW_COMMENTS_IN_A_WATCHED_COMMUNITY_V1: who wrote it and where; a
// comment in an NSFW post says neither its post nor its text.
// ISSUE316_A_NOTIFICATION_SAYS_WHAT_IT_IS_V1: "New comment in r/x" as the
// title, the author and the post in the text.
internal fun communityCommentNotificationText(
    resources: Resources,
    communityName: String,
    comment: CommunityComment,
    hideContent: Boolean,
    style: SubredditLabelStyle = SubredditLabelStyle.MODERN,
): CommunityPostNotificationText {
    if (hideContent) {
        return CommunityPostNotificationText(title = APP_NAME, text = resources.getString(R.string.notif_community_new_comments))
    }
    val title = resources.getString(R.string.notif_community_new_comment_in, postPlaceLabel(communityName, style))
    if (comment.nsfw) {
        return CommunityPostNotificationText(title, resources.getString(R.string.notif_community_nsfw_comment_text_hidden))
    }
    val body = comment.body.replace(Regex("\\s+"), " ").trim().take(COMMENT_TEXT_MAX_CHARS)
    val author = "u/${comment.author}"
    val postTitle = comment.postTitle.trim()
    return CommunityPostNotificationText(
        title,
        if (postTitle.isEmpty()) {
            resources.getString(R.string.notif_community_comment_by, author, body)
        } else {
            resources.getString(R.string.notif_community_comment_by_on, author, postTitle, body)
        },
    )
}

/**
 * POSTMENTION01_A_POST_THAT_NAMES_YOU_IS_FOUND_V1: "u/x mentioned you in r/y" and the post's title;
 * an NSFW post says neither its title nor (under hidden content) anything.
 */
internal fun postMentionNotificationText(
    resources: Resources,
    post: Post,
    hideContent: Boolean,
    style: SubredditLabelStyle = SubredditLabelStyle.MODERN,
): CommunityPostNotificationText {
    if (hideContent) {
        return CommunityPostNotificationText(title = APP_NAME, text = resources.getString(R.string.notif_post_mentions))
    }
    val title = resources.getString(R.string.notif_post_mention_title, "u/${post.author}", postPlaceLabel(post.community, style))
    return when {
        post.nsfw -> CommunityPostNotificationText(title, resources.getString(R.string.notif_community_nsfw_post_title_hidden))
        else -> CommunityPostNotificationText(
            title,
            post.title.trim().ifBlank { resources.getString(R.string.notif_community_post_without_title) },
        )
    }
}

/**
 * FOLLOWTHREAD01_ONE_NOTIFICATION_PER_FOLLOWED_POST_V1: "12 new comments" and the post's title, with
 * the newest comment when the check saw one; an NSFW post says neither.
 */
internal fun followedPostNotificationText(
    resources: Resources,
    entry: CommunityActivityEntry,
    hideContent: Boolean,
): CommunityPostNotificationText {
    if (hideContent) {
        return CommunityPostNotificationText(title = APP_NAME, text = resources.getString(R.string.notif_followed_posts_new_comments))
    }
    val count = entry.count ?: 1
    val title = resources.getQuantityString(R.plurals.followed_new_comments, count, count)
    if (entry.nsfw) return CommunityPostNotificationText(title, resources.getString(R.string.notif_community_nsfw_comment_text_hidden))
    val excerpt = entry.excerpt?.takeIf(String::isNotBlank)?.let { "\nu/${entry.author}: $it" }.orEmpty()
    return CommunityPostNotificationText(title, entry.title.trim() + excerpt)
}

/**
 * POSTMENTION02_A_PROFILE_POST_IS_ON_A_PROFILE_V1: where a post was made as people read it: a
 * profile's own community u_name is "u/name", any other "r/name".
 */
/** REFINE05_NOTIFICATIONS_FOLLOW_THE_LABEL_STYLE_V1: r/name, /r/name or name, as the reader chose (A8 missed these). */
internal fun postPlaceLabel(community: String, style: SubredditLabelStyle = SubredditLabelStyle.MODERN): String {
    if (style != SubredditLabelStyle.MODERN) return communityLabelIn(style, community, keepCase = true)
    val name = community.trim().removePrefix("/").removePrefix("r/")
    return if (name.startsWith("u_", ignoreCase = true) && name.length > 2) "u/" + name.drop(2) else "r/$name"
}

/** The comment's Reddit link, opened in Subshell like any shared Reddit link. */
internal fun communityCommentLink(communityName: String, comment: CommunityComment): String {
    val permalink = comment.permalink?.trim()?.takeIf { it.startsWith("/r/", ignoreCase = true) }
    return "https://www.reddit.com" + (permalink ?: "/r/$communityName/comments/")
}

internal object CommunityPostNotificationCenter {
    fun ensureChannel(context: Context) = ensureChannel(
        context,
        COMMUNITY_POSTS_NOTIFICATION_CHANNEL_ID,
        R.string.notif_community_new_posts,
        R.string.notif_channel_community_posts_description,
    )

    fun ensureCommentChannel(context: Context) = ensureChannel(
        context,
        COMMUNITY_COMMENTS_NOTIFICATION_CHANNEL_ID,
        R.string.notif_community_new_comments,
        R.string.notif_channel_community_comments_description,
    )

    fun ensureMentionChannel(context: Context) = ensureChannel(
        context,
        POST_MENTIONS_NOTIFICATION_CHANNEL_ID,
        R.string.notif_post_mentions,
        R.string.notif_channel_post_mentions_description,
    )

    fun ensureFollowedChannel(context: Context) = ensureChannel(
        context,
        FOLLOWED_POSTS_NOTIFICATION_CHANNEL_ID,
        R.string.notif_followed_posts,
        R.string.notif_channel_followed_posts_description,
    )

    /** NOTIFAUDIT01_ONE_ACCOUNT_KEY_FOR_THE_STORE_AND_THE_SHADE_V1: one channel builder for both. */
    private fun ensureChannel(context: Context, id: String, nameRes: Int, descriptionRes: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.applicationContext.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(id, context.getString(nameRes), NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = context.getString(descriptionRes)
            },
        )
    }

    /**
     * NOTIFAUDIT01_LOGOUT_FORGETS_COMMUNITY_NOTIFICATIONS_V1 (code review 2026-11-24): the new-post
     * and new-comment notifications of an account that logged out, as the Inbox's (INBOX08); a
     * tap on one opened the post under whichever account was active by then.
     */
    /**
     * ISSUE322: an item opened or marked read in Inbox › Activity takes its notification away too
     * (the key was made from the id as Reddit gave it, with or without its t3_/t1_ prefix).
     */
    fun cancelEntry(context: Context, accountStableId: String, entry: CommunityActivityEntry) {
        val manager = NotificationManagerCompat.from(context.applicationContext)
        val (channel, keyKind, prefix) = when (entry.stream) {
            CommunityStream.POSTS -> Triple(COMMUNITY_POSTS_NOTIFICATION_CHANNEL_ID, "community_post", "t3_")
            CommunityStream.COMMENTS -> Triple(COMMUNITY_COMMENTS_NOTIFICATION_CHANNEL_ID, "community_comment", "t1_")
            CommunityStream.MENTIONS -> Triple(POST_MENTIONS_NOTIFICATION_CHANNEL_ID, "post_mention", "t3_")
            CommunityStream.FOLLOWED -> Triple(FOLLOWED_POSTS_NOTIFICATION_CHANNEL_ID, "followed_post", "t3_")
        }
        val bare = entry.thingId.removePrefix(POST_MENTION_THING_PREFIX).removePrefix(FOLLOWED_POST_THING_PREFIX).removePrefix(prefix)
        val tag = groupKey(channel, accountStableId, entry.community)
        listOf(bare, prefix + bare).forEach { id ->
            bestEffort { manager.cancel(tag, "$keyKind:$accountStableId:$id".hashCode()) }
        }
        // FOLLOWTHREAD01_THE_SUMMARY_GOES_WITH_ITS_LAST_NOTIFICATION_V1: cancelling the only one in
        // a group left its summary in the shade, saying something was new.
        bestEffort {
            val system = context.applicationContext.getSystemService(NotificationManager::class.java) ?: return@bestEffort
            val cancelled = listOf(bare, prefix + bare).map { id -> "$keyKind:$accountStableId:$id".hashCode() }
            val others = system.activeNotifications.any { shown ->
                shown.tag == tag && shown.id != SUMMARY_NOTIFICATION_ID && shown.id !in cancelled
            }
            if (!others) manager.cancel(tag, SUMMARY_NOTIFICATION_ID)
        }
    }

    /** REFINE03: every new-post and new-comment notification of [communityName], with their summaries. */
    fun cancelCommunity(context: Context, accountStableId: String, communityName: String) {
        val manager = context.applicationContext.getSystemService(NotificationManager::class.java) ?: return
        val tags = listOf(COMMUNITY_POSTS_NOTIFICATION_CHANNEL_ID, COMMUNITY_COMMENTS_NOTIFICATION_CHANNEL_ID)
            .map { channel -> groupKey(channel, accountStableId, communityName) }
        manager.activeNotifications
            .filter { shown -> shown.tag in tags }
            .forEach { shown -> manager.cancel(shown.tag, shown.id) }
    }

    fun cancelForAccount(context: Context, accountStableId: String) {
        val manager = context.applicationContext.getSystemService(NotificationManager::class.java) ?: return
        val prefixes = ALL_CHANNELS
            .map { channel -> "$channel:${communityAccountKey(accountStableId)}:" }
        manager.activeNotifications
            .filter { shown -> shown.tag != null && prefixes.any { prefix -> shown.tag.startsWith(prefix) } }
            .forEach { shown -> manager.cancel(shown.tag, shown.id) }
    }

    /**
     * APPLOCKAUDIT01_HIDING_CONTENT_REDACTS_SHOWN_COMMUNITY_NOTIFICATIONS_V1 (code review
     * 2026-11-25): turning "Hide notification content" on redacted the Inbox's shown notifications
     * (OCB-563) but left every new-post and new-comment notification in the shade with its
     * community, title and comment text. Each is replaced in place by what a hidden one says; its
     * tap still opens the post. Returns how many were redacted.
     */
    @SuppressLint("MissingPermission") // Only notifications this app already shows are replaced.
    fun redactShownNotifications(context: Context): Int {
        val appContext = context.applicationContext
        val system = appContext.getSystemService(NotificationManager::class.java) ?: return 0
        val manager = NotificationManagerCompat.from(appContext)
        val resources = appContext.resources
        var redacted = 0
        system.activeNotifications.forEach { shown ->
            val tag = shown.tag ?: return@forEach
            val channelId = ALL_CHANNELS
                .firstOrNull { channel -> tag.startsWith("$channel:") } ?: return@forEach
            val text = resources.getString(
                when (channelId) {
                    COMMUNITY_POSTS_NOTIFICATION_CHANNEL_ID -> R.string.notif_community_new_posts
                    COMMUNITY_COMMENTS_NOTIFICATION_CHANNEL_ID -> R.string.notif_community_new_comments
                    FOLLOWED_POSTS_NOTIFICATION_CHANNEL_ID -> R.string.notif_followed_posts_new_comments
                    else -> R.string.notif_post_mentions
                },
            )
            val before = shown.notification
            val summary = before.flags and android.app.Notification.FLAG_GROUP_SUMMARY != 0
            val publicVersion = NotificationCompat.Builder(appContext, channelId)
                .setSmallIcon(R.drawable.ic_notification_subshell)
                .setContentTitle(APP_NAME)
                .setContentText(text)
                .build()
            val notification = NotificationCompat.Builder(appContext, channelId)
                .setSmallIcon(R.drawable.ic_notification_subshell)
                .setContentTitle(APP_NAME)
                .setContentText(text)
                .apply { before.contentIntent?.let(::setContentIntent) }
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_SOCIAL)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicVersion)
                .apply { before.group?.let(::setGroup) }
                .setGroupSummary(summary)
                .build()
            if (runCatching { manager.notify(tag, shown.id, notification) }.isSuccess) redacted += 1
        }
        return redacted
    }

    fun canPost(context: Context): Boolean {
        val appContext = context.applicationContext
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return NotificationManagerCompat.from(appContext).areNotificationsEnabled()
    }

    /**
     * ISSUE316_THE_COMMUNITY_ICON_IS_THE_LARGE_ICON_V1: whether this
     * community's notifications show their content (and so may show its icon):
     * not under "Hide notification content", not for a hidden community.
     */
    fun showsContent(context: Context, accountStableId: String, communityName: String): Boolean {
        val appContext = context.applicationContext
        return !AppLockSettingsStore.read(appContext).hidesNotificationContent &&
            !isHiddenCommunity(appContext, accountStableId, communityName)
    }

    /** One notification per new post, grouped per community (owner). Returns how many were posted. */
    fun postNewPosts(
        context: Context,
        accountStableId: String,
        communityName: String,
        posts: List<Post>,
        communityIcon: Bitmap? = null,
    ): Int {
        if (posts.isEmpty()) return 0
        val resources = context.applicationContext.resources
        ensureChannel(context.applicationContext)
        return postGroup(
            context = context,
            accountStableId = accountStableId,
            communityName = communityName,
            channelId = COMMUNITY_POSTS_NOTIFICATION_CHANNEL_ID,
            publicText = resources.getString(R.string.notif_community_new_posts),
            communityIcon = communityIcon,
            items = posts.map { post ->
                GroupItem(
                    key = "community_post:$accountStableId:${post.id}",
                    text = { hide -> communityPostNotificationText(resources, communityName, post, hide, widgetLabelStyle(context)) },
                    link = communityPostLink(communityName, post),
                    nsfw = post.nsfw,
                    turnOff = CommunityWatchStopReceiver.pendingIntent(context, accountStableId, communityName),
                )
            },
        )
    }

    /** ISSUE239_NEW_COMMENTS_IN_A_WATCHED_COMMUNITY_V1: as [postNewPosts], on its own channel. */
    fun postNewComments(
        context: Context,
        accountStableId: String,
        communityName: String,
        comments: List<CommunityComment>,
        communityIcon: Bitmap? = null,
    ): Int {
        if (comments.isEmpty()) return 0
        val resources = context.applicationContext.resources
        ensureCommentChannel(context.applicationContext)
        return postGroup(
            context = context,
            accountStableId = accountStableId,
            communityName = communityName,
            channelId = COMMUNITY_COMMENTS_NOTIFICATION_CHANNEL_ID,
            publicText = resources.getString(R.string.notif_community_new_comments),
            communityIcon = communityIcon,
            items = comments.map { comment ->
                GroupItem(
                    key = "community_comment:$accountStableId:${comment.id}",
                    text = { hide -> communityCommentNotificationText(resources, communityName, comment, hide, widgetLabelStyle(context)) },
                    link = communityCommentLink(communityName, comment),
                    nsfw = comment.nsfw,
                    turnOff = CommunityWatchStopReceiver.pendingIntent(context, accountStableId, communityName),
                )
            },
        )
    }

    /**
     * POSTMENTION01_A_POST_THAT_NAMES_YOU_IS_FOUND_V1: one notification per post naming the account,
     * grouped per community like new posts, on its own channel. Returns how many were posted.
     */
    fun postPostMentions(context: Context, accountStableId: String, posts: List<Post>): Int {
        if (posts.isEmpty()) return 0
        val resources = context.applicationContext.resources
        ensureMentionChannel(context.applicationContext)
        return posts.groupBy { it.community.removePrefix("r/").lowercase() }.values.sumOf { inCommunity ->
            val communityName = inCommunity.first().community.removePrefix("r/")
            postGroup(
                context = context,
                accountStableId = accountStableId,
                communityName = communityName,
                channelId = POST_MENTIONS_NOTIFICATION_CHANNEL_ID,
                publicText = resources.getString(R.string.notif_post_mentions),
                communityIcon = null,
                items = inCommunity.map { post ->
                    GroupItem(
                        key = "post_mention:$accountStableId:${post.id}",
                        text = { hide -> postMentionNotificationText(resources, post, hide, widgetLabelStyle(context)) },
                        link = communityPostLink(communityName, post),
                        nsfw = post.nsfw,
                    )
                },
            )
        }
    }

    /**
     * FOLLOWTHREAD01_ONE_NOTIFICATION_PER_FOLLOWED_POST_V1: [entry] is the post's Activity row, with
     * every comment not read yet; a notification still shown is updated without alerting again.
     */
    fun postFollowedPost(context: Context, accountStableId: String, entry: CommunityActivityEntry): Int {
        val resources = context.applicationContext.resources
        ensureFollowedChannel(context.applicationContext)
        val link = entry.permalink?.trim()?.takeIf { it.startsWith("/r/", ignoreCase = true) || it.startsWith("/user/", ignoreCase = true) }
            ?: "/r/${entry.community}/comments/${entry.postId}/"
        return postGroup(
            context = context,
            accountStableId = accountStableId,
            communityName = entry.community,
            channelId = FOLLOWED_POSTS_NOTIFICATION_CHANNEL_ID,
            publicText = resources.getString(R.string.notif_followed_posts_new_comments),
            communityIcon = null,
            items = listOf(
                GroupItem(
                    key = "followed_post:$accountStableId:${entry.postId}",
                    text = { hide -> followedPostNotificationText(resources, entry, hide) },
                    link = "https://www.reddit.com$link",
                    nsfw = entry.nsfw,
                    stopFollowing = FollowedPostStopReceiver.pendingIntent(context, accountStableId, entry),
                ),
            ),
        )
    }

    private val ALL_CHANNELS = listOf(
        COMMUNITY_POSTS_NOTIFICATION_CHANNEL_ID,
        COMMUNITY_COMMENTS_NOTIFICATION_CHANNEL_ID,
        POST_MENTIONS_NOTIFICATION_CHANNEL_ID,
        FOLLOWED_POSTS_NOTIFICATION_CHANNEL_ID,
    )

    private class GroupItem(
        val key: String,
        val text: (hideContent: Boolean) -> CommunityPostNotificationText,
        val link: String,
        val nsfw: Boolean,
        /** FOLLOWTHREAD01: a followed post's "Stop following"; such a notification alerts once. */
        val stopFollowing: PendingIntent? = null,
        /** REFINE03: a watched community's "Turn off for r/x". */
        val turnOff: PendingIntent? = null,
    )

    @SuppressLint("MissingPermission") // canPost checked the permission first.
    private fun postGroup(
        context: Context,
        accountStableId: String,
        communityName: String,
        channelId: String,
        publicText: String,
        communityIcon: Bitmap?,
        items: List<GroupItem>,
    ): Int {
        val appContext = context.applicationContext
        if (items.isEmpty() || !canPost(appContext)) return 0
        val labelStyle = widgetLabelStyle(appContext)
        val manager = NotificationManagerCompat.from(appContext)
        // SECAUDIT29_HIDDEN_COMMUNITIES_ARE_NOTIFIED_WITHOUT_THEIR_NAME_V1
        // (security audit #29): a community the reader hid from the Communities
        // list can still be watched; its notifications say no more than hidden
        // content does, so its name does not appear in the shade.
        val hideContent = !showsContent(appContext, accountStableId, communityName)
        val group = groupKey(channelId, accountStableId, communityName)
        val publicVersion = NotificationCompat.Builder(appContext, channelId)
            .setSmallIcon(R.drawable.ic_notification_subshell)
            .setContentTitle(APP_NAME)
            .setContentText(publicText)
            .build()
        var posted = 0
        items.forEach { item ->
            val text = item.text(hideContent)
            val open = PendingIntent.getActivity(
                appContext,
                item.key.hashCode(),
                Intent(Intent.ACTION_VIEW, Uri.parse(item.link))
                    .setClass(appContext, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = NotificationCompat.Builder(appContext, channelId)
                .setSmallIcon(R.drawable.ic_notification_subshell)
                .setContentTitle(text.title)
                .setContentText(text.text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text.text))
                // ISSUE316_THE_COMMUNITY_ICON_IS_THE_LARGE_ICON_V1: Google's
                // "source of content" icon; never on hidden content or NSFW.
                .apply { if (communityIcon != null && !hideContent && !item.nsfw) setLargeIcon(communityIcon) }
                .setContentIntent(open)
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_SOCIAL)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicVersion)
                .setGroup(group)
                .apply {
                    item.stopFollowing?.let { stop ->
                        setOnlyAlertOnce(true)
                        addAction(0, appContext.getString(R.string.notif_stop_following), stop)
                    }
                    item.turnOff?.let { turnOff ->
                        // A hidden community's name stays out of the shade, in the action too.
                        val label = if (hideContent) {
                            appContext.getString(R.string.notif_turn_off_this_community)
                        } else {
                            appContext.getString(R.string.notif_turn_off_for_community, postPlaceLabel(communityName, labelStyle))
                        }
                        addAction(0, label, turnOff)
                    }
                }
                .build()
            runCatching { manager.notify(group, item.key.hashCode(), notification) }
                .onSuccess { posted += 1 }
        }
        if (posted > 0) {
            val summaryText = items.first().text(hideContent)
            val summary = NotificationCompat.Builder(appContext, channelId)
                .setSmallIcon(R.drawable.ic_notification_subshell)
                .setContentTitle(if (hideContent) summaryText.title else postPlaceLabel(communityName, labelStyle))
                .setContentText(publicText)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicVersion)
                .setGroup(group)
                .setGroupSummary(true)
                .setAutoCancel(true)
                .apply { if (items.any { it.stopFollowing != null }) setOnlyAlertOnce(true) }
                .build()
            bestEffort { manager.notify(group, SUMMARY_NOTIFICATION_ID, summary) }
        }
        return posted
    }

    private fun isHiddenCommunity(context: Context, accountStableId: String, communityName: String): Boolean =
        runCatching {
            SealedKeysPreferences.of(context)
                .getStringSet(hiddenCommunityNamesPreferenceKey(accountStableId), emptySet())
                .orEmpty()
                .any { hidden -> hidden.equals(communityName.removePrefix("r/"), ignoreCase = true) }
        }.getOrDefault(false)

    private fun groupKey(channelId: String, accountStableId: String, communityName: String): String =
        "$channelId:${communityAccountKey(accountStableId)}:" + communityName.lowercase()
}

/** The app's own name, as the launcher shows it; not translated. */
private const val APP_NAME = "subshell"
private const val COMMENT_TEXT_MAX_CHARS = 300
private const val SUMMARY_NOTIFICATION_ID = 0

/**
 * NOTIFAUDIT01_LOGOUT_FORGETS_COMMUNITY_NOTIFICATIONS_V1 (code review 2026-11-24): what a logout
 * leaves behind for [accountStableId]: its new-post and new-comment notifications and what it had
 * seen (a later sign-in starts with a silent baseline, as the Inbox does since INBOX08).
 */
internal fun forgetCommunityPostNotificationsForAccount(context: Context, accountStableId: String) {
    val account = accountStableId.trim()
    if (account.isEmpty()) return
    bestEffort { CommunityPostNotificationCenter.cancelForAccount(context, account) }
    bestEffort { CommunityPostSeenStore(context).forgetAccount(account) }
    bestEffort { CommunityActivityStore(context).forgetAccount(account) }
    bestEffort { PostMentionSeenStore(context).forgetAccount(account) }
    bestEffort { FollowedPostStore(context).forgetAccount(account) }
    // INBOXSWIPE01_A_QUEUE_ITEM_CAN_BE_MARKED_READ_V1: the queue items this account marked read.
    bestEffort { io.github.brealorg.subshell.inbox.ModQueueReadMarks.get(context).forget(account) }
}
