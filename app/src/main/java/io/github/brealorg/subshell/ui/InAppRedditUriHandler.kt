package io.github.brealorg.subshell.ui

import androidx.compose.ui.platform.UriHandler

// ISSUE41_IN_APP_REDDIT_LINKS_V1
// Links tapped inside Subshell went to the platform: a reddit.com link then
// reached Subshell only if it was the verified reddit.com handler, and
// otherwise opened a browser. Reddit links now stay in the app and take the
// same path as an incoming VIEW intent; every other link goes to the platform
// as before.
internal class InAppRedditUriHandler(
    private val platform: UriHandler,
    private val onRedditLink: (String) -> Unit,
) : UriHandler {
    override fun openUri(uri: String) {
        when {
            isInAppRedditLink(uri) -> onRedditLink(uri.trim())
            // SECHARDEN05_ONLY_WEB_AND_MAIL_LINKS_LEAVE_THE_APP_V1 (security audit run 1, h13): every
            // caller filters today; a later one that does not cannot hand intent:, file: or a
            // custom scheme from content to the platform.
            leavesForThePlatform(uri) -> platform.openUri(uri)
        }
    }
}

internal fun leavesForThePlatform(uri: String): Boolean {
    val scheme = uri.trim().substringBefore(':', missingDelimiterValue = "").lowercase()
    return scheme == "https" || scheme == "http" || scheme == "mailto"
}

internal fun isInAppRedditLink(uri: String): Boolean =
    resolveRedditTarget(uri) != null || isRedditWebLink(uri)
