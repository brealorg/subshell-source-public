package io.github.brealorg.subshell.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.data.privateprefs.SealedKeysPreferences
import io.github.brealorg.subshell.ui.SubshellSettings
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import io.github.brealorg.subshell.ui.theme.ThemePalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * WIDGETPICTURES01_A_WIDGET_HAS_ITS_OWN_SETUP_V1: the widget's own look, at the top of its setup.
 * Each change is stored and drawn at once; the setup stays open.
 */
@Composable
internal fun WidgetLookSection(
    look: WidgetLook,
    offersPictures: Boolean,
    onChange: (WidgetLook) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        if (offersPictures) {
            ListItem(
                content = { Text(stringResource(R.string.widget_setup_pictures)) },
                supportingContent = { Text(stringResource(R.string.widget_setup_pictures_summary)) },
                trailingContent = { Switch(checked = look.pictures, onCheckedChange = null) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.toggleable(
                    value = look.pictures,
                    role = Role.Switch,
                    onValueChange = { on -> onChange(look.copy(pictures = on)) },
                ),
            )
        }
        ListItem(
            content = { Text(stringResource(R.string.widget_setup_background)) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
        val choices = listOf(
            WidgetBackground.THEME to R.string.widget_setup_background_theme,
            WidgetBackground.NEUTRAL to R.string.widget_setup_background_neutral,
        )
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp)) {
            choices.forEachIndexed { index, (background, label) ->
                SegmentedButton(
                    selected = look.background == background,
                    onClick = { onChange(look.copy(background = background)) },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = choices.size),
                ) { Text(stringResource(label)) }
            }
        }
    }
}

/** The setup screens wear the reader's theme, read off the main thread before the first frame. */
@Composable
internal fun WidgetSetupTheme(context: Context, content: @Composable () -> Unit) {
    val stored by produceState<SubshellSettings?>(null) {
        value = withContext(Dispatchers.IO) { storedThemeSettings(SealedKeysPreferences.of(context.applicationContext)) }
    }
    val theme = stored ?: return
    SubshellTheme(
        mode = theme.themeMode,
        dynamicColor = theme.dynamicColor,
        pureBlack = theme.pureBlackDarkTheme,
        textScale = theme.appTextScale.factor,
        uiScale = theme.appUiScale.factor,
        palette = ThemePalette(theme.themeColour, theme.themeStyle, theme.themeContrast),
        content = content,
    )
}

/** Stores [look] for the widget and draws it again; running sessions read it with their data. */
internal fun ComponentActivity.storeWidgetLook(appWidgetId: Int, look: WidgetLook, widget: () -> GlanceAppWidget) {
    WidgetLookStore.write(applicationContext, appWidgetId, look)
    SubshellWidgets.markChanged()
    val app = applicationContext
    // On the widgets' own scope: a change made just before Done is still drawn after the finish.
    SubshellWidgets.launch {
        widgetReadOrNull {
            widget().update(app, GlanceAppWidgetManager(app).getGlanceIdBy(appWidgetId))
        }
    }
}

/**
 * WIDGETPICTURES01_THE_INBOX_WIDGET_HAS_A_SETUP_V1: the Inbox widget's look (its background). It
 * is optional when the widget is added and offered again from its Reconfigure (both Android 12+:
 * xml-v31/inbox_widget_info.xml). It shows nothing of the Inbox, so the app lock does not ask
 * first. The launcher starts it, so it is exported; it acts only on this app's Inbox widgets.
 */
class InboxWidgetConfigureActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val appWidgetId = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        if (!isOwnWidget(this, appWidgetId, InboxWidgetReceiver::class.java)) {
            setResult(RESULT_CANCELED, result)
            finish()
            return
        }
        // Every change is stored as it is made, so leaving the setup any way keeps the widget.
        setResult(RESULT_OK, result)
        enableEdgeToEdge()
        setContent {
            WidgetSetupTheme(applicationContext) {
                var look by remember { mutableStateOf<WidgetLook?>(null) }
                LaunchedEffect(appWidgetId) {
                    look = withContext(Dispatchers.IO) { WidgetLookStore.read(applicationContext, appWidgetId) }
                }
                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = { Text(stringResource(R.string.widget_setup_title)) },
                            actions = {
                                TextButton(onClick = { finish() }) { Text(stringResource(R.string.widget_setup_done)) }
                            },
                        )
                    },
                ) { padding ->
                    Column(Modifier.fillMaxSize().padding(padding)) {
                        val shown = look ?: return@Column
                        WidgetLookSection(shown, offersPictures = false) { changed ->
                            look = changed
                            storeWidgetLook(appWidgetId, changed) { InboxWidget() }
                        }
                    }
                }
            }
        }
    }
}

internal fun isOwnWidget(context: Context, appWidgetId: Int, receiver: Class<*>): Boolean {
    if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return false
    val provider = AppWidgetManager.getInstance(context).getAppWidgetInfo(appWidgetId)?.provider
    return provider == ComponentName(context, receiver)
}
