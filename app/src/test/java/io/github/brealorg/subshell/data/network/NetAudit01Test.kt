package io.github.brealorg.subshell.data.network

import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.bestEffort
import io.github.brealorg.subshell.data.account.PostVoteFailureKind
import io.github.brealorg.subshell.data.account.PostVotePhase
import io.github.brealorg.subshell.data.account.PostVoteUiState
import io.github.brealorg.subshell.data.auth.OAuthProvider
import io.github.brealorg.subshell.data.auth.OAuthProviderConfiguration
import io.github.brealorg.subshell.data.auth.OAuthTokenEndpointClient
import io.github.brealorg.subshell.data.error.FailureDetails
import io.github.brealorg.subshell.data.error.failureDetailsOrNull
import io.github.brealorg.subshell.ui.UiText
import io.github.brealorg.subshell.ui.error.postVoteErrorPresentation
import io.github.brealorg.subshell.update.UpdateApkDownloader
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** NETAUDIT01_* (network layer review, 2026-12-01). */
class NetAudit01Test {
    // NETAUDIT01_THE_UPDATE_DOWNLOAD_HAS_NO_WHOLE_CALL_LIMIT_V1
    @Test
    fun theUpdateDownloadIsNotCutOffAfterThirtySeconds() {
        val field = UpdateApkDownloader::class.java.getDeclaredField("client").apply { isAccessible = true }
        val client = field.get(UpdateApkDownloader()) as OkHttpClient
        assertEquals(0, client.callTimeoutMillis)
        assertEquals(SubshellOkHttpClientFactory.MEDIA_READ_TIMEOUT_SECONDS * 1000, client.readTimeoutMillis.toLong())
    }

    // NETAUDIT01_TOKEN_CALLS_ARE_NEVER_SENT_TWICE_V1
    @Test
    fun aCodeExchangeWhoseAnswerIsLostIsNotSentAgain() = runBlocking {
        val posts = AtomicInteger()
        ServerSocket(0).use { server ->
            thread(isDaemon = true) {
                bestEffort {
                    while (true) {
                        val socket = server.accept()
                        thread(isDaemon = true) { serve(socket, posts) }
                    }
                }
            }
            // Every call goes to the local server; OkHttp's own retry sits below this interceptor.
            val local = SubshellOkHttpClientFactory.create().newBuilder()
                .addInterceptor { chain ->
                    val url = chain.request().url.newBuilder().scheme("http").host("127.0.0.1").port(server.localPort).build()
                    chain.proceed(chain.request().newBuilder().url(url).build())
                }
                .build()
            // A first call leaves a pooled connection, as a running app has.
            local.newCall(Request.Builder().url("https://example.test/warm").build()).execute().use { }

            OAuthTokenEndpointClient(callFactory = local, configuration = configuration, userAgent = "subshell-test/1.0")
                .exchangeAuthorizationCode("single-use")
        }
        assertEquals(1, posts.get())
    }

    // NETAUDIT01_A_WRITE_SAYS_RATE_LIMIT_OR_SERVER_PROBLEM_NOT_REJECTED_V1
    @Test
    fun aRateLimitedOrFailingVoteIsNotCalledRejected() {
        fun message(status: Int): Int = (
            postVoteErrorPresentation(
                PostVoteUiState(
                    phase = PostVotePhase.FAILED,
                    failureKind = PostVoteFailureKind.HTTP,
                    retryable = true,
                    failureDetails = FailureDetails(httpStatusCode = status, retryable = true),
                ),
            ).message as UiText.Resource
            ).id
        assertEquals(R.string.error_read_reddit_s_request_limit_was_reached, message(429))
        assertEquals(R.string.error_read_reddit_had_a_server_problem_try_again, message(503))
        assertEquals(R.string.error_write_reddit_rejected_the_vote_request, message(400))
    }

    // NETAUDIT01_A_RATE_LIMITED_READ_SAYS_HOW_LONG_V1
    @Test
    fun aRateLimitedReadTakesRedditsRateWindow() {
        fun details(status: Int) = NetworkResult.HttpFailure(
            statusCode = status,
            retryable = true,
            metadata = NetworkResponseMetadata(status, 0L, NetworkRateLimit(0.0, 600.0, 240_000L), null),
        ).failureDetailsOrNull()
        assertEquals(240_000L, details(429)?.retryAfterMs)
        assertNull(details(403)?.retryAfterMs)
    }

    private val configuration = OAuthProviderConfiguration(
        provider = OAuthProvider.REDDIT,
        authorizationEndpoint = "https://example.test/authorize".toHttpUrl(),
        tokenEndpoint = "https://example.test/token".toHttpUrl(),
        revokeEndpoint = "https://example.test/revoke".toHttpUrl(),
        clientId = "client-id",
        redirectUri = "subshell-auth-test://oauth/callback",
        scopes = setOf("read", "identity"),
        permanentAccess = true,
    )

    /** Answers GETs; reads a POST, counts it, and closes the connection without an answer. */
    private fun serve(socket: Socket, posts: AtomicInteger): Unit = socket.use {
        val input = BufferedInputStream(socket.getInputStream())
        while (true) {
            val head = readHead(input) ?: return@use
            val length = Regex("(?im)^content-length:\\s*(\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
            repeat(length) { input.read() }
            if (head.startsWith("POST")) {
                posts.incrementAndGet()
                return@use
            }
            socket.getOutputStream().apply {
                write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nContent-Type: text/plain\r\n\r\nok".toByteArray())
                flush()
            }
        }
    }

    private fun readHead(input: InputStream): String? {
        val bytes = StringBuilder()
        while (!bytes.endsWith("\r\n\r\n")) {
            val next = input.read()
            if (next < 0) return null
            bytes.append(next.toChar())
        }
        return bytes.toString()
    }
}
