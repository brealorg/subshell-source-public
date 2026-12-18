package io.github.brealorg.subshell.data.diagnostics

import java.net.URI
import java.util.Locale

/**
 * DIAGDETAIL01_A_FAILURE_SAYS_WHERE_IT_HAPPENED_V1 (diagnostic report review 2026-12-17: Media3's
 * 1004 came back six times in two weeks and the report could not say what threw): where a local
 * failure happened, in words that name no content. A code location (class, method, line, as the
 * crash records keep them), and for media what Media3 said about it: where the error came from
 * (source, renderer, unexpected), the decoder and the sample format, and which kind of host
 * served the media (a fixed list; any other host is "other"). Never an address, an ID or a message.
 */
data class FailureDiagnosticDetail(
    val codeLocation: String? = null,
    val mediaErrorType: String? = null,
    val mediaDecoder: String? = null,
    val mediaMime: String? = null,
    val mediaHost: String? = null,
) {
    init {
        require(codeLocation == null || codeLocation.matches(CODE_LOCATION_PATTERN))
        require(mediaErrorType == null || mediaErrorType.matches(SAFE_ENUM_TOKEN_PATTERN))
        require(mediaDecoder == null || mediaDecoder.matches(DECODER_PATTERN))
        require(mediaMime == null || mediaMime.matches(MIME_PATTERN))
        require(mediaHost == null || mediaHost in MEDIA_HOST_TOKENS)
    }

    val isEmpty: Boolean
        get() = this == FailureDiagnosticDetail()

    companion object {
        /** Each value that does not fit its pattern is left out rather than refused. */
        internal fun safe(
            codeLocation: String? = null,
            mediaErrorType: String? = null,
            mediaDecoder: String? = null,
            mediaMime: String? = null,
            mediaHost: String? = null,
        ): FailureDiagnosticDetail? = FailureDiagnosticDetail(
            codeLocation = codeLocation?.takeIf { it.matches(CODE_LOCATION_PATTERN) },
            mediaErrorType = mediaErrorType?.takeIf { it.matches(SAFE_ENUM_TOKEN_PATTERN) },
            mediaDecoder = mediaDecoder?.takeIf { it.matches(DECODER_PATTERN) },
            mediaMime = mediaMime?.lowercase(Locale.ROOT)?.takeIf { it.matches(MIME_PATTERN) },
            mediaHost = mediaHost?.takeIf { it in MEDIA_HOST_TOKENS },
        ).takeUnless { it.isEmpty }
    }
}

/**
 * DIAGDETAIL01_A_FAILURE_SAYS_WHERE_IT_HAPPENED_V1: the first frame of the deepest cause, as
 * "Class.method:line" (the app's own package left off). The release build keeps class names and
 * line numbers (-dontobfuscate), so the location is readable.
 */
internal fun Throwable.diagnosticCodeLocation(): String? {
    val root = generateSequence(this) { it.cause }.take(MAX_CAUSE_WALK).last()
    val frame = root.stackTrace.firstOrNull() ?: stackTrace.firstOrNull() ?: return null
    val className = frame.className.removePrefix(APP_PACKAGE_PREFIX)
    return "$className.${frame.methodName}:${frame.lineNumber}".takeIf { it.matches(CODE_LOCATION_PATTERN) }
}

/** DIAGDETAIL01: the simple class name of the deepest cause (Media3 wraps the real one). */
internal fun Throwable.diagnosticRootExceptionClass(): String? =
    generateSequence(this) { it.cause }.take(MAX_CAUSE_WALK).last().diagnosticExceptionClass()

/**
 * DIAGDETAIL01_A_MEDIA_HOST_IS_A_KIND_NOT_AN_ADDRESS_V1: Reddit's own media hosts and the few
 * providers the app plays are named; every other host is "other", so a report never says which
 * site a reader opened.
 */
internal fun diagnosticMediaHost(uri: String?): String? {
    val host = uri?.let { runCatching { URI(it.trim()).host }.getOrNull() }
        ?.lowercase(Locale.ROOT)
        ?.removePrefix("www.")
        ?: return null
    return when {
        host == "v.redd.it" -> "v_redd_it"
        host == "i.redd.it" -> "i_redd_it"
        host == "preview.redd.it" -> "preview_redd_it"
        host == "external-preview.redd.it" -> "external_preview_redd_it"
        host == "reddit.com" || host.endsWith(".reddit.com") || host.endsWith(".redditmedia.com") -> "reddit"
        host == "redgifs.com" || host.endsWith(".redgifs.com") -> "redgifs"
        host == "imgur.com" || host.endsWith(".imgur.com") -> "imgur"
        host == "streamable.com" || host.endsWith(".streamable.com") -> "streamable"
        else -> "other"
    }
}

internal val MEDIA_HOST_TOKENS = setOf(
    "v_redd_it",
    "i_redd_it",
    "preview_redd_it",
    "external_preview_redd_it",
    "reddit",
    "redgifs",
    "imgur",
    "streamable",
    "other",
)

private const val APP_PACKAGE_PREFIX = "io.github.brealorg.subshell."
private const val MAX_CAUSE_WALK = 8
internal val CODE_LOCATION_PATTERN = Regex("[A-Za-z0-9_.$<>-]{1,200}:-?[0-9]{1,7}")
private val DECODER_PATTERN = Regex("[A-Za-z0-9_.-]{1,80}")
private val MIME_PATTERN = Regex("[a-z0-9.+-]{1,32}/[a-z0-9.+-]{1,48}")
