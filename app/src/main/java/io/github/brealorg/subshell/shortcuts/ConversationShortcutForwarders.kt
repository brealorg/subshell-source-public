package io.github.brealorg.subshell.shortcuts

import android.content.Context
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import io.github.brealorg.subshell.bestEffort
import io.github.brealorg.subshell.inbox.pushConversationShortcut
import java.io.File

/**
 * SEC320REVIEW01_OLDER_CONVERSATION_SHORTCUTS_ARE_PUBLISHED_AGAIN_V1 (review of #320,
 * 2026-12-01): conversation shortcuts from 1.0.7 and older name MainActivity and carry no
 * process token, so since SEC320 they open only the app, and a sender's shortcut was published
 * again only when that sender wrote. Once per install, every conversation shortcut that does
 * not go through [LauncherShortcutLaunchActivity] is published again under the same id
 * (pinned and cached copies follow the id).
 */
internal object ConversationShortcutForwarders {
    internal const val MARKER_FILE = "conversation-shortcut-forwarders-v1"
    private const val PREFIX = "conversation:"

    fun runOnceInTheBackground(context: Context) {
        val appContext = context.applicationContext
        Thread({ runOnce(appContext) }, "subshell-conversation-shortcuts").apply {
            isDaemon = true
            start()
        }
    }

    @Synchronized
    fun runOnce(context: Context, shortcuts: () -> List<ShortcutInfoCompat> = { publishedShortcuts(context) }) {
        val marker = File(File(context.noBackupFilesDir, "migrations"), MARKER_FILE)
        if (runCatching { marker.isFile }.getOrDefault(false)) return
        bestEffort {
            shortcuts().forEach { shortcut ->
                if (!shortcut.id.startsWith(PREFIX)) return@forEach
                if (shortcut.intent.component?.className == LauncherShortcutLaunchActivity::class.java.name) return@forEach
                val account = shortcut.id.removePrefix(PREFIX).substringBeforeLast(':').takeIf(String::isNotEmpty)
                    ?: return@forEach
                val sender = shortcut.shortLabel.toString().takeIf(String::isNotBlank) ?: return@forEach
                pushConversationShortcut(context, account, sender)
            }
        }
        bestEffort {
            marker.parentFile?.mkdirs()
            marker.writeText("done\n")
        }
    }

    private fun publishedShortcuts(context: Context): List<ShortcutInfoCompat> =
        ShortcutManagerCompat.getShortcuts(
            context,
            ShortcutManagerCompat.FLAG_MATCH_DYNAMIC or
                ShortcutManagerCompat.FLAG_MATCH_PINNED or
                ShortcutManagerCompat.FLAG_MATCH_CACHED,
        )
}
