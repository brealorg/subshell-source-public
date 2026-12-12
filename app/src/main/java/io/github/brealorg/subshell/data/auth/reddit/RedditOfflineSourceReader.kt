package io.github.brealorg.subshell.data.auth.reddit

import io.github.brealorg.subshell.data.RepositoryPageRequest
import io.github.brealorg.subshell.data.account.customFeedPathSegments
import io.github.brealorg.subshell.data.auth.AuthAccountSessionCoordinator
import io.github.brealorg.subshell.data.auth.AuthSessionResult
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditFeedTarget
import io.github.brealorg.subshell.data.auth.CommunityReadFailure
import io.github.brealorg.subshell.data.auth.OfflineReadTarget
import io.github.brealorg.subshell.data.auth.OfflineSourcePage
import io.github.brealorg.subshell.data.auth.OfflineSourceReader
import io.github.brealorg.subshell.data.auth.RedditAccessProfile
import io.github.brealorg.subshell.data.auth.toFailureDetails
import io.github.brealorg.subshell.data.error.failureDetailsOrNull
import io.github.brealorg.subshell.data.network.JsonGetRequest
import io.github.brealorg.subshell.data.network.NetworkEndpoint
import io.github.brealorg.subshell.data.network.NetworkPage
import io.github.brealorg.subshell.data.network.NetworkResult
import io.github.brealorg.subshell.data.network.SubshellNetworkJson
import io.github.brealorg.subshell.data.network.map
import io.github.brealorg.subshell.data.network.reddit.RedditListingNetworkDataSource
import io.github.brealorg.subshell.data.network.reddit.RedditReadListingDto
import io.github.brealorg.subshell.data.network.reddit.toNetworkPage
import io.github.brealorg.subshell.model.Post
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call

// OFFLINENIGHT02_A_SAVE_NEVER_TOUCHES_THE_READERS_FEED_V1: holds no cache store.
internal class RedditOfflineSourceReader(
    private val callFactory: Call.Factory,
    private val endpoint: NetworkEndpoint,
    private val userAgent: String,
    private val configuration: RedditAccessProfile,
    private val accountCoordinator: AuthAccountSessionCoordinator,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : OfflineSourceReader {
    override suspend fun page(
        accountStableId: String,
        target: OfflineReadTarget,
        after: String?,
        limit: Int,
    ): OfflineSourcePage? = withContext(ioDispatcher) {
        // At night the token has run out, so a missing network shows first as a failed refresh: that
        // is "no connection", not "sign in again".
        val session = accountCoordinator.ensureConfiguredAccessTokenForAccount(accountStableId)
        if (session is AuthSessionResult.EndpointFailure) throw CommunityReadFailure(session.result.toFailureDetails())
        val client = activeAccountRedditClient(
            callFactory = callFactory,
            endpoint = endpoint,
            userAgent = userAgent,
            configuration = configuration,
            accountCoordinator = accountCoordinator,
            accountStableId = accountStableId,
        ) ?: return@withContext null
        val result: NetworkResult<NetworkPage<Post>> = if (target.customFeedPath != null) {
            client.getJson(
                request = redditCustomFeedPostsJsonRequest(target.customFeedPath, after, limit) ?: return@withContext null,
                deserializer = RedditReadListingDto.serializer(),
            ).map { listing -> listing.toNetworkPage(SubshellNetworkJson.providerJson, System.currentTimeMillis() / 1_000L) }
        } else {
            val feed = target.mainFeed
                ?.let { AuthenticatedRedditFeedTarget.main(it, target.sort, target.timePeriod) }
                ?: AuthenticatedRedditFeedTarget.community(requireNotNull(target.communityName), target.sort, target.timePeriod)
            RedditListingNetworkDataSource(client).posts(
                community = feed.listingCommunityName,
                sort = feed.toRedditListingSort(),
                timePeriod = feed.effectiveTimePeriod,
                request = RepositoryPageRequest(cursor = after, limit = limit),
            )
        }
        when (result) {
            is NetworkResult.Success -> OfflineSourcePage(result.value.items, result.value.nextCursor)
            else -> throw CommunityReadFailure(requireNotNull(result.failureDetailsOrNull()))
        }
    }
}

/** The custom feed's Hot list, as the feed itself is read; null for a path that is not a custom feed. */
internal fun redditCustomFeedPostsJsonRequest(feedPath: String, after: String?, limit: Int): JsonGetRequest? =
    customFeedPathSegments(feedPath)?.let { segments ->
        JsonGetRequest(
            pathSegments = segments + "hot",
            queryParameters = buildList {
                add("raw_json" to "1")
                add("limit" to limit.toString())
                after?.trim()?.takeIf(String::isNotEmpty)?.let { cursor -> add("after" to cursor) }
            },
        )
    }
