package io.github.brealorg.subshell.data.account

import io.github.brealorg.subshell.model.Comment

/** FOLLOWTHREAD02: one read of a thread's newest comments, flat, each with its parent. */
internal sealed interface LiveCommentsRead {
    data class Loaded(val comments: List<Comment>, val authorFullnames: Map<String, String>) : LiveCommentsRead

    data class Failed(val rateLimited: Boolean) : LiveCommentsRead
}
