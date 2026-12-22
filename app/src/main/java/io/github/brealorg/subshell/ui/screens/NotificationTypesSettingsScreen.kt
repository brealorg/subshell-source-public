package io.github.brealorg.subshell.ui.screens

import io.github.brealorg.subshell.bestEffort
import io.github.brealorg.subshell.update.appNotificationSettingsIntent
import io.github.brealorg.subshell.update.androidAllowsNotifications
import io.github.brealorg.subshell.inbox.InboxNotificationChannel
import io.github.brealorg.subshell.inbox.InboxNotificationChannels
import io.github.brealorg.subshell.communityposts.FOLLOWED_POSTS_NOTIFICATION_CHANNEL_ID
import io.github.brealorg.subshell.communityposts.POST_MENTIONS_NOTIFICATION_CHANNEL_ID
import androidx.compose.material3.TextButton
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import io.github.brealorg.subshell.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.components.RouteTopBar
import io.github.brealorg.subshell.ui.components.rememberRouteTopBarScrollBehavior
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.ui.graphics.Color
import io.github.brealorg.subshell.ui.symbols.Symbols

// NOTIFY01A1R2_NOTIFICATION_TYPES_SUBSCREEN_PRESENTATION_V1
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationTypesSettingsScreen(
    state: SubshellState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val enabled = state.inboxNotificationsEnabled
    val context = LocalContext.current
    // REFINE02_ANDROID_TURNED_OFF_NOTIFICATIONS_IS_SAID_V1: the switches below said nothing when
    // Android shows none of them; read again on return from Android's settings.
    var androidAllows by remember { mutableStateOf(androidAllowsNotifications(context)) }
    // INBOXCHANNELS01_A_TYPE_ANDROID_BLOCKS_SAYS_SO_V1 (#327): each type has its own Android
    // channel, so one can be off in Android's settings while its switch here is on.
    var blockedChannels by remember { mutableStateOf(notificationTypeBlockedChannels(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        androidAllows = androidAllowsNotifications(context)
        blockedChannels = notificationTypeBlockedChannels(context)
    }

    val routeTopBarScroll = rememberRouteTopBarScrollBehavior()
    Column(modifier.fillMaxSize().nestedScroll(routeTopBarScroll.nestedScrollConnection)) {
        RouteTopBar(
            title = { Text(stringResource(R.string.sw_notification_types)) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        Symbols.ArrowBack,
                        contentDescription = stringResource(R.string.sw_back),
                    )
                }
            },
            scrollBehavior = routeTopBarScroll,
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 8.dp,
                bottom = 32.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item("notification-types-supporting") {
                Text(
                    text = stringResource(R.string.sw_choose_what_you_want_to_be_notified),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            if (!androidAllows) {
                item("notification-types-android-off") {
                    AndroidNotificationsOffCard(
                        title = stringResource(R.string.notifications_android_off_title),
                        text = stringResource(R.string.notifications_android_off_text),
                    )
                }
            }

            item("notification-types-group") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        NotificationTypeRow(
                            title = stringResource(R.string.sw_replies),
                            description = stringResource(R.string.sw_post_and_comment_replies),
                            offInAndroid = InboxNotificationChannel.REPLIES.id in blockedChannels,
                            checked = state.notifyReplies,
                            enabled = enabled,
                            onCheckedChange = state::updateNotifyReplies,
                        )

                        NotificationTypeDivider()

                        NotificationTypeRow(
                            title = stringResource(R.string.sw_mentions),
                            description = stringResource(R.string.sw_username_mentions),
                            offInAndroid = InboxNotificationChannel.MENTIONS.id in blockedChannels,
                            checked = state.notifyMentions,
                            enabled = enabled,
                            onCheckedChange = state::updateNotifyMentions,
                        )

                        NotificationTypeDivider()

                        // POSTMENTION01_A_POST_THAT_NAMES_YOU_IS_FOUND_V1: Reddit gives apps only
                        // mentions in comments; this one searches for posts.
                        NotificationTypeRow(
                            title = stringResource(R.string.sw_post_mentions),
                            description = stringResource(R.string.sw_post_mentions_description),
                            offInAndroid = POST_MENTIONS_NOTIFICATION_CHANNEL_ID in blockedChannels,
                            checked = state.notifyPostMentions,
                            enabled = enabled,
                            onCheckedChange = state::updateNotifyPostMentions,
                        )

                        NotificationTypeDivider()

                        // FOLLOWTHREAD01_POSTS_YOU_FOLLOW_NOTIFY_V1: found by a check of its own, so
                        // it does not wait for Inbox notifications.
                        NotificationTypeRow(
                            title = stringResource(R.string.sw_followed_posts),
                            description = stringResource(R.string.sw_followed_posts_description),
                            offInAndroid = FOLLOWED_POSTS_NOTIFICATION_CHANNEL_ID in blockedChannels,
                            checked = state.notifyFollowedPosts,
                            enabled = true,
                            onCheckedChange = state::updateNotifyFollowedPosts,
                        )

                        NotificationTypeDivider()

                        NotificationTypeRow(
                            title = stringResource(R.string.sw_private_messages),
                            description = stringResource(R.string.sw_reddit_messages),
                            offInAndroid = InboxNotificationChannel.PRIVATE_MESSAGES.id in blockedChannels,
                            checked = state.notifyPrivateMessages,
                            enabled = enabled,
                            onCheckedChange =
                                state::updateNotifyPrivateMessages,
                        )

                        NotificationTypeDivider()

                        NotificationTypeRow(
                            title = stringResource(R.string.sw_reddit_notices),
                            description = stringResource(R.string.sw_system_messages),
                            offInAndroid = InboxNotificationChannel.REDDIT_NOTICES.id in blockedChannels,
                            checked = state.notifyRedditNotices,
                            enabled = enabled,
                            onCheckedChange =
                                state::updateNotifyRedditNotices,
                        )

                        NotificationTypeDivider()

                        NotificationTypeRow(
                            title = stringResource(R.string.sw_modmail),
                            description = stringResource(R.string.sw_moderator_conversations),
                            offInAndroid = InboxNotificationChannel.MODMAIL.id in blockedChannels,
                            checked = state.notifyModmail,
                            enabled = enabled,
                            onCheckedChange = state::updateNotifyModmail,
                        )
                    }
                }
            }

            // INBOXCHANNELS01_ANDROID_SETS_HOW_EACH_TYPE_SOUNDS_V1 (#327)
            item("notification-types-android-settings") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.notification_types_sound_in_android),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = { bestEffort { context.startActivity(appNotificationSettingsIntent(context)) } },
                    ) { Text(stringResource(R.string.notification_types_open_android_settings)) }
                }
            }
        }
    }
}

@Composable
internal fun NotificationTypeRow(
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    offInAndroid: Boolean = false,
) {
    // M3225_SETTINGS_ROWS_ARE_LIST_ITEMS_V1: an M3 ListItem inside its card,
    // with ListItem's own disabled colours.
    ListItem(
        content = { Text(title) },
        supportingContent = {
            if (offInAndroid) {
                Column {
                    Text(description)
                    Text(
                        stringResource(R.string.notification_type_off_in_android),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            } else {
                Text(description)
            }
        },
        trailingContent = {
            Switch(checked = checked, enabled = enabled, onCheckedChange = null)
        },
        enabled = enabled,
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = onCheckedChange,
        ),
    )
}

@Composable
internal fun NotificationTypeDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        color = MaterialTheme.colorScheme.outlineVariant,
    )
}

/** REFINE02_ANDROID_TURNED_OFF_NOTIFICATIONS_IS_SAID_V1: what Android turned off, and the way to its settings. */
@Composable
internal fun AndroidNotificationsOffCard(title: String, text: String) {
    val context = LocalContext.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 4.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.padding(top = 4.dp, end = 8.dp),
            )
            TextButton(
                onClick = { bestEffort { context.startActivity(appNotificationSettingsIntent(context)) } },
                modifier = Modifier.align(Alignment.End),
            ) { Text(stringResource(R.string.notifications_android_off_open)) }
        }
    }
}

private fun notificationTypeBlockedChannels(context: android.content.Context): Set<String> =
    InboxNotificationChannels.blockedChannelIds(
        context,
        InboxNotificationChannel.entries.map { it.id } +
            listOf(POST_MENTIONS_NOTIFICATION_CHANNEL_ID, FOLLOWED_POSTS_NOTIFICATION_CHANNEL_ID),
    )
