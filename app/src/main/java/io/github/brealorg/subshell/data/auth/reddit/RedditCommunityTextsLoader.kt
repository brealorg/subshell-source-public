package io.github.brealorg.subshell.data.auth.reddit

import io.github.brealorg.subshell.data.RepositoryPageRequest
import io.github.brealorg.subshell.data.auth.AuthAccountSessionCoordinator
import io.github.brealorg.subshell.data.auth.RedditAccessProfile
import io.github.brealorg.subshell.data.diagnostics.RedditReadDiagnostics
import io.github.brealorg.subshell.data.network.JsonGetRequest
import io.github.brealorg.subshell.data.network.NetworkEndpoint
import io.github.brealorg.subshell.data.network.NetworkResult
import io.github.brealorg.subshell.data.network.SubshellHttpClient
import io.github.brealorg.subshell.data.network.reddit.RedditListingNetworkDataSource
import io.github.brealorg.subshell.data.network.reddit.RedditListingSort
import io.github.brealorg.subshell.data.network.reddit.RedditReadListingDto
import io.github.brealorg.subshell.data.network.reddit.communityTexts
import io.github.brealorg.subshell.data.network.reddit.redditListingJsonRequest
import io.github.brealorg.subshell.topics.CommunityTextReader
import io.github.brealorg.subshell.topics.CommunityTopics
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.Call

private const val PARALLEL_READS = 4

/**
 * TOPICSUGGEST01_MUTED_TEXTS_ARE_READ_ONCE_V1: title and short description of communities, from
 * each one's own about page (/api/info is blocked for this app, #281), with the asking account's
 * token and only while it is the active one. Read only.
 */
internal class RedditCommunityTextsLoader(
    private val callFactory: Call.Factory,
    private val endpoint: NetworkEndpoint,
    private val userAgent: String,
    private val configuration: RedditAccessProfile,
    private val accountCoordinator: AuthAccountSessionCoordinator,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : CommunityTextReader {
    override suspend fun texts(account: String, names: List<String>): Map<String, CommunityTopics.Known>? =
        withContext(ioDispatcher) { client(account)?.let { readCommunityTexts(it, names) } }

    override suspend fun seenInAll(account: String): Map<String, CommunityTopics.Known>? =
        withContext(ioDispatcher) { client(account)?.let { readTextsInAll(it) } }

    private suspend fun client(account: String): SubshellHttpClient? =
        activeAccountRedditClient(
            callFactory = callFactory,
            endpoint = endpoint,
            userAgent = userAgent,
            configuration = configuration,
            accountCoordinator = accountCoordinator,
            accountStableId = account,
        )
}

private const val ALL_PAGES = 2

/** Two pages of 100 posts: about 150 communities (measured 2026-12-19). Null when the first page failed. */
internal suspend fun readTextsInAll(client: SubshellHttpClient): Map<String, CommunityTopics.Known>? {
    val found = LinkedHashMap<String, CommunityTopics.Known>()
    var cursor: String? = null
    repeat(ALL_PAGES) { page ->
        val result = client.getJson(
            redditListingJsonRequest(
                community = "all",
                sort = RedditListingSort.HOT,
                request = RepositoryPageRequest(cursor = cursor, limit = RedditListingNetworkDataSource.REDDIT_MAX_LISTING_LIMIT),
                communityDetail = true,
            ),
            RedditReadListingDto.serializer(),
        )
        val listing = (result as? NetworkResult.Success)?.value ?: return found.takeIf { page > 0 }
        found.putAll(listing.communityTexts())
        cursor = listing.data.after ?: return found
    }
    return found
}

/**
 * The communities of [names] Reddit answered for. One it refuses (banned, private, gone) has no
 * text and is not asked for again; after any other failure the rest are not asked.
 */
internal suspend fun readCommunityTexts(
    client: SubshellHttpClient,
    names: List<String>,
    rateLimitIsLow: () -> Boolean = { RedditReadDiagnostics.rateLimitIsLow() },
): Map<String, CommunityTopics.Known> = coroutineScope {
    val gate = Semaphore(PARALLEL_READS)
    val stopped = AtomicBoolean(false)
    names.map { name ->
        async {
            gate.withPermit {
                if (stopped.get() || rateLimitIsLow()) return@withPermit null
                val result = client.getJson(
                    JsonGetRequest(listOf("r", name, "about"), listOf("raw_json" to "1")),
                    CommunityTextDto.serializer(),
                )
                when {
                    result is NetworkResult.Success -> result.value.data.let { about ->
                        name to CommunityTopics.Known(
                            "${about.title.orEmpty()} | ${about.publicDescription.orEmpty()}",
                            about.over18 == true,
                        )
                    }
                    result is NetworkResult.HttpFailure && (result.statusCode in REFUSED || result.statusCode in REDIRECTS) ->
                        name to CommunityTopics.Known("")
                    else -> {
                        stopped.set(true)
                        null
                    }
                }
            }
        }
    }.awaitAll().filterNotNull().toMap()
}

private val REFUSED = setOf(403, 404)

/** REVIEW115_A_MISSING_COMMUNITY_DOES_NOT_STOP_THE_REST_V1: one that is gone may answer with a redirect. */
private val REDIRECTS = 300..399

@Serializable
internal data class CommunityTextDto(val data: CommunityTextDataDto = CommunityTextDataDto())

@Serializable
internal data class CommunityTextDataDto(
    val title: String? = null,
    @SerialName("public_description") val publicDescription: String? = null,
    val over18: Boolean? = null,
)
