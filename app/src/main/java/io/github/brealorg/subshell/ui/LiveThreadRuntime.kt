package io.github.brealorg.subshell.ui

import androidx.compose.runtime.staticCompositionLocalOf
import io.github.brealorg.subshell.data.account.LiveCommentsRead
import io.github.brealorg.subshell.model.Comment

// FOLLOWTHREAD02: what a thread's Live needs from Reddit and the stored thread.
internal data class LiveThreadEntryPoints(
    /** Account, post, community. */
    val read: suspend (String, String, String) -> LiveCommentsRead = { _, _, _ -> LiveCommentsRead.Failed(rateLimited = false) },
    /** Account, post, comments; folds them into the stored New thread, which the screen follows. */
    val merge: suspend (String, String, List<Comment>) -> Boolean = { _, _, _ -> false },
)

internal val LocalLiveThread = staticCompositionLocalOf { LiveThreadEntryPoints() }
