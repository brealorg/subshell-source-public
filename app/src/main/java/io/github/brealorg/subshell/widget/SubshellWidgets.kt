package io.github.brealorg.subshell.widget

import io.github.brealorg.subshell.ui.communityLabelIn
import io.github.brealorg.subshell.R
import androidx.glance.LocalContext
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import io.github.brealorg.subshell.ui.shortAgeText
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.update
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.ColorFilter
import androidx.glance.layout.ContentScale
import androidx.glance.layout.size
import androidx.glance.unit.ColorProvider
import android.graphics.Bitmap
import io.github.brealorg.subshell.model.ActivityKind
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.semantics.testTag
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import io.github.brealorg.subshell.MainActivity
import io.github.brealorg.subshell.shortcuts.LauncherShortcutTarget
import io.github.brealorg.subshell.shortcuts.launcherShortcutTargetIntent
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * ISSUE267_INBOX_AND_POSTS_WIDGETS_V1 (#267): two home-screen widgets, built
 * with Google's Glance, in the reader's theme (WIDGETTHEME01, #326).
 * - Inbox: the unread count and the newest Inbox items; an item opens as its
 *   notification would (same launch key, same account rules), the header
 *   opens the Inbox.
 * - Posts: the stored posts of Home or one community the reader picks
 *   (`PostsWidgetConfigureActivity`); a post opens like a Reddit link.
 * They are drawn again whenever the stored data may have changed: after the
 * background Inbox check, when the app goes to the background, when the app
 * lock changes, and by the launcher every 30 minutes.
 */
internal object SubshellWidgets {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Work that must outlive the screen that started it (a widget setup's last change). */
    fun launch(block: suspend () -> Unit) {
        scope.launch { block() }
    }

    fun requestRefresh(context: Context) {
        val appContext = context.applicationContext
        scope.launch { refresh(appContext) }
    }

    /**
     * OFFLINEAUDIT01_A_RUNNING_WIDGET_READS_ITS_DATA_AGAIN_V1 (code review 2026-11-26): Glance keeps
     * a widget's session for a while after it draws, and an update that reaches a running session
     * only recomposes it; the data was read once before the composition, so a refresh (the app
     * lock hiding content, a new Posts source) could draw the old values. Each refresh counts up
     * [revision], which the compositions read their data again on.
     */
    val revision = kotlinx.coroutines.flow.MutableStateFlow(0L)

    /** What a widget shows may have changed: read it again (running sessions too) and draw. */
    fun markChanged() {
        revision.update { it + 1 }
    }

    suspend fun refresh(context: Context) {
        val appContext = context.applicationContext
        markChanged()
        listOf(InboxWidget(), PostsWidget()).forEach { widget ->
            try {
                widget.updateAll(appContext)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A widget that cannot be drawn now is drawn at its next refresh.
            }
        }
    }
}

class InboxWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = InboxWidget()

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        WidgetLookStore.forget(context, appWidgetIds)
    }
}

class PostsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = PostsWidget()

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        PostsWidgetSourceStore.forget(context, appWidgetIds)
        WidgetLookStore.forget(context, appWidgetIds)
    }
}

internal class InboxWidget : GlanceAppWidget() {
    // WIDGETPICTURES01_A_NARROW_WIDGET_SHOWS_TEXT_ALONE_V1: drawn for the size it has.
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val firstRevision = SubshellWidgets.revision.value
        val first = InboxWidgetDraw(
            SubshellWidgetData.inbox(context),
            System.currentTimeMillis() / 1_000,
            storedWidgetColours(context),
            WidgetLookStore.read(context, appWidgetId),
        )
        val actions = InboxWidgetActions(context)
        provideContent {
            // OFFLINEAUDIT01_A_RUNNING_WIDGET_READS_ITS_DATA_AGAIN_V1
            // WIDGETTHEME01_THE_WIDGETS_WEAR_THE_READERS_COLOURS_V1: the theme is read again with the data.
            val draw = rememberWidgetData(first, firstRevision, SubshellWidgets.revision) {
                InboxWidgetDraw(
                    SubshellWidgetData.inbox(context),
                    System.currentTimeMillis() / 1_000,
                    storedWidgetColours(context),
                    WidgetLookStore.read(context, appWidgetId),
                )
            }
            SubshellWidgetTheme(draw.colours) {
                InboxWidgetBody(draw.content, draw.nowEpochSeconds, actions, draw.look)
            }
        }
    }
}

private class InboxWidgetDraw(
    val content: InboxWidgetContent,
    val nowEpochSeconds: Long,
    val colours: androidx.glance.color.ColorProviders?,
    val look: WidgetLook,
)

private class PostsWidgetDraw(
    val content: PostsWidgetContent,
    val colours: androidx.glance.color.ColorProviders?,
    val look: WidgetLook,
    val pictures: Map<String, Bitmap>,
)

/** The widget's look, its colours, and the rows' pictures when the reader wants them. */
private suspend fun postsWidgetDraw(context: Context, appWidgetId: Int): PostsWidgetDraw {
    val content = SubshellWidgetData.posts(context, PostsWidgetSourceStore.read(context, appWidgetId))
    val look = WidgetLookStore.read(context, appWidgetId)
    val pictures = if (look.pictures && content is PostsWidgetContent.Shown) {
        widgetPictures(context, content.rows.mapNotNull { row -> row.picture?.let { row.id to it } }.toMap())
    } else {
        emptyMap()
    }
    return PostsWidgetDraw(content, storedWidgetColours(context), look, pictures)
}

internal class PostsWidget : GlanceAppWidget() {
    // WIDGETPICTURES01_A_NARROW_WIDGET_SHOWS_TEXT_ALONE_V1
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val firstRevision = SubshellWidgets.revision.value
        val first = postsWidgetDraw(context, appWidgetId)
        val actions = PostsWidgetActions(context)
        provideContent {
            // OFFLINEAUDIT01_A_RUNNING_WIDGET_READS_ITS_DATA_AGAIN_V1: the source is read again too.
            // WIDGETTHEME01_THE_WIDGETS_WEAR_THE_READERS_COLOURS_V1: and the theme.
            // WIDGETPICTURES01_A_WIDGET_HAS_ITS_OWN_SETUP_V1: and its look and pictures.
            val draw = rememberWidgetData(first, firstRevision, SubshellWidgets.revision) {
                postsWidgetDraw(context, appWidgetId)
            }
            SubshellWidgetTheme(draw.colours) {
                PostsWidgetBody(draw.content, actions, draw.look, draw.pictures)
            }
        }
    }
}

/**
 * OFFLINEAUDIT01_A_RUNNING_WIDGET_READS_ITS_DATA_AGAIN_V1: [first] (read at [firstRevision]) until
 * [revision] moves on; then [load] again, keeping the last value shown while it reads.
 */
@Composable
internal fun <T> rememberWidgetData(
    first: T,
    firstRevision: Long,
    revision: kotlinx.coroutines.flow.StateFlow<Long>,
    load: suspend () -> T,
): T {
    // Collected inside produceState: a Glance session has no activity lifecycle, and
    // LIFECYCLECOLLECT01 keeps plain collectAsState out of app sources.
    val state = produceState(first, revision, firstRevision) {
        revision.filter { it != firstRevision }.collectLatest { value = load() }
    }
    return state.value
}

/**
 * The intents an Inbox widget starts. A row opens its item as a notification tap does, through
 * [InboxWidgetItemLaunchActivity], which adds the launch key in the process
 * (SEC320_THE_WIDGET_NEVER_CARRIES_THE_LAUNCH_KEY_V1).
 */
internal class InboxWidgetActions(private val context: Context) {
    fun openApp(): Intent = mainActivityIntent(context)

    // SEC320_A_SHORTCUT_TAP_CARRIES_THE_PROCESS_TOKEN_V1: through the shortcut forwarder.
    // SECHARDEN01_A_SHORTCUT_TAP_NAMES_SUBSHELLS_OWN_TARGET_V1: the header is no published
    // shortcut, so it carries a seal of its target.
    fun openInbox(accountStableId: String): Intent {
        val target = LauncherShortcutTarget.Inbox(accountStableId, requestId = 0L)
        return launcherShortcutTargetIntent(target)
            .putExtra(
                io.github.brealorg.subshell.shortcuts.LAUNCHER_SHORTCUT_SEAL_EXTRA,
                io.github.brealorg.subshell.shortcuts.launcherShortcutTargetSeal(context, target),
            )
            .setClass(context, io.github.brealorg.subshell.shortcuts.LauncherShortcutLaunchActivity::class.java)
    }

    fun openItem(accountStableId: String, itemId: String): Intent =
        inboxWidgetItemIntent(context, accountStableId, itemId)
}

/** Posts and places open as Reddit links do, inside Subshell. */
internal class PostsWidgetActions(private val context: Context) {
    fun openApp(): Intent = mainActivityIntent(context)

    fun openSource(source: PostsWidgetSource): Intent = when (val community = source.community) {
        // WIDGETAUDIT01_REDDITS_FRONT_PAGE_IS_HOME_V1: the launcher intent opened whatever page
        // the app was last on; Home opens Home, as a community opens its feed.
        null -> openLink("https://www.reddit.com/")
        else -> openLink("https://www.reddit.com/r/$community/")
    }

    fun openLink(link: String): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse(link))
            .setClass(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
}

private fun mainActivityIntent(context: Context): Intent =
    Intent(context, MainActivity::class.java)
        .setAction(Intent.ACTION_MAIN)
        .addCategory(Intent.CATEGORY_LAUNCHER)

@Composable
internal fun InboxWidgetBody(
    content: InboxWidgetContent,
    nowEpochSeconds: Long,
    actions: InboxWidgetActions,
    look: WidgetLook = WidgetLook(),
) {
    val context = LocalContext.current
    val wide = LocalSize.current.width.value >= WIDGET_PICTURES_MIN_WIDTH_DP
    when (content) {
        InboxWidgetContent.SignedOut -> WidgetMessage(
            look = look,
            title = context.getString(R.string.widget_inbox_title),
            message = context.getString(R.string.widget_inbox_signed_out),
            onClick = actionStartActivity(actions.openApp()),
        )
        InboxWidgetContent.Locked -> WidgetMessage(
            look = look,
            title = context.getString(R.string.app_name),
            message = context.getString(R.string.widget_inbox_locked),
            onClick = actionStartActivity(actions.openApp()),
        )
        is InboxWidgetContent.NotStored -> WidgetMessage(
            look = look,
            title = context.getString(R.string.widget_inbox_title),
            message = context.getString(R.string.widget_inbox_not_stored),
            onClick = actionStartActivity(actions.openInbox(content.accountStableId)),
        )
        is InboxWidgetContent.Shown -> WidgetFrame(
            look = look,
            title = context.getString(R.string.widget_inbox_title),
            badge = content.unreadCount.takeIf { count -> count > 0 }?.let { count -> context.getString(R.string.widget_inbox_unread_count, count) },
            onHeaderClick = actionStartActivity(actions.openInbox(content.accountStableId)),
            note = content.updatedEpochMs?.let { at ->
                context.getString(R.string.widget_posts_updated, android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(at)))
            },
        ) {
            if (content.rows.isEmpty()) {
                WidgetHint(context.getString(R.string.widget_inbox_empty))
            } else {
                LazyColumn(GlanceModifier.fillMaxSize()) {
                    items(content.rows, itemId = { row -> row.id.hashCode().toLong() }) { row ->
                        InboxWidgetRowView(
                            row = row,
                            look = look,
                            showIcon = wide,
                            age = widgetAge(row.createdEpochSeconds, nowEpochSeconds)?.let { age -> shortAgeText(age, context.resources) },
                            onClick = actionStartActivity(actions.openItem(content.accountStableId, row.id)),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun PostsWidgetBody(
    content: PostsWidgetContent,
    actions: PostsWidgetActions,
    look: WidgetLook = WidgetLook(),
    pictures: Map<String, Bitmap> = emptyMap(),
) {
    val context = LocalContext.current
    val wide = LocalSize.current.width.value >= WIDGET_PICTURES_MIN_WIDTH_DP
    when (content) {
        PostsWidgetContent.SignedOut -> WidgetMessage(
            look = look,
            title = context.getString(R.string.widget_posts_title),
            message = context.getString(R.string.widget_posts_signed_out),
            onClick = actionStartActivity(actions.openApp()),
        )
        PostsWidgetContent.Locked -> WidgetMessage(
            look = look,
            title = context.getString(R.string.app_name),
            message = context.getString(R.string.widget_posts_locked),
            onClick = actionStartActivity(actions.openApp()),
        )
        is PostsWidgetContent.NotStored -> WidgetMessage(
            look = look,
            title = content.source.label(context),
            message = context.getString(R.string.widget_posts_not_stored, content.source.label(context)),
            onClick = actionStartActivity(actions.openSource(content.source)),
        )
        is PostsWidgetContent.Shown -> WidgetFrame(
            look = look,
            title = content.source.label(context),
            badge = null,
            onHeaderClick = actionStartActivity(actions.openSource(content.source)),
            note = content.updatedEpochMs?.let { at ->
                context.getString(R.string.widget_posts_updated, android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(at)))
            },
        ) {
            if (content.rows.isEmpty()) {
                WidgetHint(
                    context.getString(if (content.allLeftOut) R.string.widget_posts_all_left_out else R.string.widget_posts_empty),
                )
            } else {
                LazyColumn(GlanceModifier.fillMaxSize()) {
                    items(content.rows, itemId = { row -> row.id.hashCode().toLong() }) { row ->
                        PostsWidgetRowView(
                            row = row,
                            look = look,
                            picture = if (wide && look.pictures) pictures[row.id] else null,
                            showCommunity = content.source.community == null,
                            onClick = actionStartActivity(actions.openLink(row.link)),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WidgetFrame(
    look: WidgetLook,
    title: String,
    badge: String?,
    onHeaderClick: Action,
    note: String? = null,
    body: @Composable () -> Unit,
) {
    Column(
        GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .cornerRadius(24.dp)
            .background(look.frameColour())
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(
            GlanceModifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp).clickable(onHeaderClick),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
                modifier = GlanceModifier.defaultWeight(),
            )
            if (note != null) {
                Text(
                    text = note,
                    style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp),
                    maxLines = 1,
                )
            }
            if (badge != null) {
                Text(
                    text = badge,
                    style = TextStyle(
                        color = GlanceTheme.colors.onPrimaryContainer,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    modifier = GlanceModifier
                        .background(GlanceTheme.colors.primaryContainer)
                        .cornerRadius(12.dp)
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
        Spacer(GlanceModifier.height(6.dp))
        body()
    }
}

@Composable
private fun WidgetMessage(look: WidgetLook, title: String, message: String, onClick: Action) {
    Column(
        GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .cornerRadius(24.dp)
            .background(look.frameColour())
            .padding(16.dp)
            .clickable(onClick),
    ) {
        Text(
            text = title,
            style = TextStyle(
                color = GlanceTheme.colors.onSurface,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
            ),
            maxLines = 1,
        )
        Spacer(GlanceModifier.height(6.dp))
        Text(
            text = message,
            style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 14.sp),
        )
    }
}

@Composable
private fun WidgetHint(text: String) {
    Box(GlanceModifier.fillMaxSize().padding(8.dp), contentAlignment = Alignment.Center) {
        Text(text = text, style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 14.sp))
    }
}

@Composable
private fun InboxWidgetRowView(row: InboxWidgetRow, look: WidgetLook, showIcon: Boolean, age: String?, onClick: Action) {
    val unreadPrefix = LocalContext.current.getString(R.string.widget_inbox_unread_prefix)
    val title = if (row.title == WIDGET_UNTITLED_MESSAGE) LocalContext.current.getString(R.string.widget_message) else row.title
    Column(GlanceModifier.fillMaxWidth().padding(bottom = 4.dp)) {
        Row(
            GlanceModifier
                .fillMaxWidth()
                .background(look.rowColour())
                .cornerRadius(16.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .clickable(onClick)
                .semantics {
                    contentDescription = buildString {
                        if (row.unread) append(unreadPrefix)
                        append(row.sender).append(". ").append(title).append(". ").append(row.preview)
                    }
                },
        ) {
            // WIDGETPICTURES01_AN_INBOX_ROW_SHOWS_ITS_KIND_V1: the Inbox screen's icon, in a tinted
            // circle; the row's description already says what it is.
            if (showIcon) {
                Box(
                    GlanceModifier
                        .size(32.dp)
                        .cornerRadius(16.dp)
                        .background(GlanceTheme.colors.secondaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        provider = ImageProvider(inboxWidgetKindIcon(row.kind)),
                        contentDescription = null,
                        modifier = GlanceModifier.size(18.dp).semantics { testTag = WIDGET_KIND_ICON_TAG },
                        colorFilter = ColorFilter.tint(GlanceTheme.colors.onSecondaryContainer),
                    )
                }
                Spacer(GlanceModifier.width(10.dp))
            }
            Column(GlanceModifier.defaultWeight()) {
                Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (row.unread) {
                        Box(
                            GlanceModifier
                                .width(8.dp)
                                .height(8.dp)
                                .cornerRadius(4.dp)
                                .background(GlanceTheme.colors.primary),
                        ) {}
                        Spacer(GlanceModifier.width(6.dp))
                    }
                    Text(
                        text = row.sender,
                        style = TextStyle(
                            color = GlanceTheme.colors.onSurface,
                            fontSize = 14.sp,
                            fontWeight = if (row.unread) FontWeight.Bold else FontWeight.Medium,
                        ),
                        maxLines = 1,
                        modifier = GlanceModifier.defaultWeight(),
                    )
                    if (age != null) {
                        Text(
                            text = age,
                            style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp),
                            maxLines = 1,
                        )
                    }
                }
                Text(
                    text = title,
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurface,
                        fontSize = 13.sp,
                        fontWeight = if (row.unread) FontWeight.Medium else FontWeight.Normal,
                    ),
                    maxLines = 1,
                )
                if (row.preview.isNotBlank()) {
                    Text(
                        text = row.preview,
                        style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 13.sp),
                        maxLines = 2,
                    )
                }
            }
        }
    }
}

internal const val WIDGET_PICTURE_TAG = "widget-picture"
internal const val WIDGET_KIND_ICON_TAG = "widget-kind-icon"

/** WIDGETPICTURES01_AN_INBOX_ROW_SHOWS_ITS_KIND_V1: as the Inbox screen's `kindIcon`. */
internal fun inboxWidgetKindIcon(kind: ActivityKind): Int = when (kind) {
    ActivityKind.REPLY, ActivityKind.POST_REPLY -> R.drawable.ic_widget_inbox_reply
    ActivityKind.MENTION -> R.drawable.ic_widget_inbox_mention
    ActivityKind.MESSAGE -> R.drawable.ic_widget_inbox_message
    ActivityKind.MOD -> R.drawable.ic_widget_inbox_mod
    ActivityKind.COMMUNITY_POSTS -> R.drawable.ic_widget_inbox_community_posts
    ActivityKind.COMMUNITY_COMMENTS -> R.drawable.ic_widget_inbox_community_comments
}

@Composable
private fun PostsWidgetRowView(row: PostsWidgetRow, look: WidgetLook, picture: Bitmap?, showCommunity: Boolean, onClick: Action) {
    val resources = LocalContext.current.resources
    val meta = buildString {
        if (showCommunity) append(communityLabelIn(widgetLabelStyle(LocalContext.current), row.community, keepCase = true)).append(" · ")
        append(resources.getQuantityString(R.plurals.points_compact, row.score, widgetCount(row.score)))
        append(" · ")
        append(resources.getQuantityString(R.plurals.comments_compact, row.comments, widgetCount(row.comments)))
    }
    Column(GlanceModifier.fillMaxWidth().padding(bottom = 4.dp)) {
        Row(
            GlanceModifier
                .fillMaxWidth()
                .background(look.rowColour())
                .cornerRadius(16.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .clickable(onClick),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(GlanceModifier.defaultWeight()) {
                Text(
                    text = row.title,
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurface,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    maxLines = 3,
                )
                Spacer(GlanceModifier.height(2.dp))
                Text(
                    text = meta,
                    style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp),
                    maxLines = 2,
                )
            }
            // WIDGETPICTURES01_A_POST_ROW_SHOWS_ITS_PICTURE_V1: beside the text, as a feed's compact
            // card; the title already names the post, so the picture is not read out.
            if (picture != null) {
                Spacer(GlanceModifier.width(10.dp))
                Image(
                    provider = ImageProvider(picture),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = GlanceModifier.size(WIDGET_PICTURE_DP.dp).cornerRadius(12.dp).semantics { testTag = WIDGET_PICTURE_TAG },
                )
            }
        }
    }
}

/**
 * WIDGETPICTURES01_A_WIDGET_HAS_ITS_OWN_SETUP_V1: Theme is Google's widget background (the
 * secondary container, rows on the surface); Neutral is the plain background with rows a step
 * above it.
 */
@Composable
private fun WidgetLook.frameColour(): ColorProvider = when (background) {
    WidgetBackground.THEME -> GlanceTheme.colors.widgetBackground
    WidgetBackground.NEUTRAL -> GlanceTheme.colors.background
}

@Composable
private fun WidgetLook.rowColour(): ColorProvider = when (background) {
    WidgetBackground.THEME -> GlanceTheme.colors.surface
    WidgetBackground.NEUTRAL -> GlanceTheme.colors.surfaceVariant
}
