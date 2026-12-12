package io.github.brealorg.subshell.data.auth.reddit

import io.github.brealorg.subshell.data.auth.CommunityReadFailure
import io.github.brealorg.subshell.data.error.failureDetailsOrNull
import io.github.brealorg.subshell.data.auth.AuthAccountSessionCoordinator
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditCommunityNewPostsLoader
import io.github.brealorg.subshell.data.auth.COMMUNITY_NEW_COMMENTS_PAGE_LIMIT
import io.github.brealorg.subshell.data.auth.COMMUNITY_NEW_POSTS_PAGE_LIMIT
import io.github.brealorg.subshell.data.auth.CommunityComment
import io.github.brealorg.subshell.data.auth.FollowedThreadRead
import io.github.brealorg.subshell.data.auth.ThreadComment
import io.github.brealorg.subshell.data.auth.RedditAccessProfile
import io.github.brealorg.subshell.data.network.JsonGetRequest
import io.github.brealorg.subshell.data.network.NetworkEndpoint
import io.github.brealorg.subshell.data.network.NetworkResult
import io.github.brealorg.subshell.data.network.reddit.RedditListingSort
import io.github.brealorg.subshell.data.network.reddit.redditCommentsJsonRequest
import io.github.brealorg.subshell.data.network.reddit.RedditReadListingDto
import io.github.brealorg.subshell.data.network.reddit.redditSearchJsonRequest
import io.github.brealorg.subshell.data.network.reddit.toNetworkPage
import io.github.brealorg.subshell.data.network.SubshellNetworkJson
import io.github.brealorg.subshell.data.RepositoryPageRequest
import io.github.brealorg.subshell.data.RedditCommentSort
import io.github.brealorg.subshell.data.RedditSearchOrder
import io.github.brealorg.subshell.data.RedditSearchSort
import io.github.brealorg.subshell.data.auth.POST_MENTION_SEARCH_LIMIT
import io.github.brealorg.subshell.data.auth.PostMentionSearchPage
import io.github.brealorg.subshell.model.Post
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerialName
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.Serializable
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// ISSUE239_NEW_POSTS_IN_A_WATCHED_COMMUNITY_V1: the first New page of a
// community, read with the active account's own token. Read only, never cached.
internal class RedditCommunityNewPostsLoader(
    private val callFactory: Call.Factory,
    private val endpoint: NetworkEndpoint,
    private val userAgent: String,
    private val configuration: RedditAccessProfile,
    private val accountCoordinator: AuthAccountSessionCoordinator,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AuthenticatedRedditCommunityNewPostsLoader {
    override suspend fun load(accountStableId: String, communityName: String): List<Post>? =
        readCommunityListingWithAccount(
            callFactory = callFactory,
            endpoint = endpoint,
            userAgent = userAgent,
            configuration = configuration,
            accountCoordinator = accountCoordinator,
            ioDispatcher = ioDispatcher,
            accountStableId = accountStableId,
            communityName = communityName,
            sort = RedditListingSort.NEW,
            limit = COMMUNITY_NEW_POSTS_PAGE_LIMIT,
            throwOnFailure = true,
        )

    // ISSUE239_NEW_COMMENTS_IN_A_WATCHED_COMMUNITY_V1: /r/<name>/comments, the
    // community's newest comments, with the same token and guards as the posts.
    override suspend fun loadComments(accountStableId: String, communityName: String): List<CommunityComment>? =
        withContext(ioDispatcher) {
            val client = activeAccountRedditClient(
                callFactory = callFactory,
                endpoint = endpoint,
                userAgent = userAgent,
                configuration = configuration,
                accountCoordinator = accountCoordinator,
                accountStableId = accountStableId,
            ) ?: return@withContext null
            when (
                val result = client.getJson(
                    request = redditCommunityCommentsJsonRequest(communityName),
                    deserializer = RedditCommunityCommentsListingDto.serializer(),
                )
            ) {
                is NetworkResult.Success -> result.value.toCommunityComments()
                // NOTIFAUDIT01_A_FAILED_COMMUNITY_READ_IS_A_FAILURE_V1
                else -> throw CommunityReadFailure(requireNotNull(result.failureDetailsOrNull()))
            }
        }

    // ISSUE316_THE_COMMUNITY_ICON_IS_THE_LARGE_ICON_V1: /r/<name>/about, read
    // only when a notification is about to be shown.
    override suspend fun loadIconUrl(accountStableId: String, communityName: String): String? =
        withContext(ioDispatcher) {
            val client = activeAccountRedditClient(
                callFactory = callFactory,
                endpoint = endpoint,
                userAgent = userAgent,
                configuration = configuration,
                accountCoordinator = accountCoordinator,
                accountStableId = accountStableId,
            ) ?: return@withContext null
            when (
                val result = client.getJson(
                    request = redditCommunityIconJsonRequest(communityName),
                    deserializer = RedditCommunityIconAboutDto.serializer(),
                )
            ) {
                is NetworkResult.Success -> result.value.iconUrl()
                else -> null
            }
        }

    // POSTMENTION01_A_POST_THAT_NAMES_YOU_IS_FOUND_V1: one New page of Reddit's post search for the
    // name, with the same token and guards; the caller keeps only posts that name u/name.
    override suspend fun loadPostMentions(accountStableId: String, username: String, after: String?): PostMentionSearchPage? =
        withContext(ioDispatcher) {
            val client = activeAccountRedditClient(
                callFactory = callFactory,
                endpoint = endpoint,
                userAgent = userAgent,
                configuration = configuration,
                accountCoordinator = accountCoordinator,
                accountStableId = accountStableId,
            ) ?: return@withContext null
            when (
                val result = client.getJson(
                    request = redditPostMentionSearchJsonRequest(username, after),
                    deserializer = RedditReadListingDto.serializer(),
                )
            ) {
                is NetworkResult.Success ->
                    result.value.toNetworkPage(SubshellNetworkJson.providerJson, System.currentTimeMillis() / 1_000L)
                        .let { page -> PostMentionSearchPage(page.items, page.nextCursor) }
                else -> throw CommunityReadFailure(requireNotNull(result.failureDetailsOrNull()))
            }
        }

    // FOLLOWTHREAD01_NEW_COMMENTS_ARE_COUNTED_BY_REDDIT_V1: the thread sorted by New, top level only.
    override suspend fun loadFollowedThread(accountStableId: String, postId: String): FollowedThreadRead? =
        read(
            accountStableId,
            redditCommentsJsonRequest(postId, RedditCommentSort.NEW, limit = FOLLOWED_THREAD_COMMENT_LIMIT, depth = 1),
            ListSerializer(RedditFollowedThreadListingDto.serializer()),
        ) { listings -> listings.toFollowedThread() }

    override suspend fun loadThreadComments(accountStableId: String, communityName: String): List<ThreadComment>? =
        read(
            accountStableId,
            redditThreadCommentsJsonRequest(communityName),
            RedditFollowedThreadListingDto.serializer(),
        ) { listing -> listing.threadComments() }

    override suspend fun loadOwnCommentIds(accountStableId: String, username: String): Set<String>? =
        read(
            accountStableId,
            JsonGetRequest(
                pathSegments = listOf("user", username.trim().removePrefix("u/"), "comments"),
                queryParameters = listOf("raw_json" to "1", "limit" to "100", "sort" to "new"),
            ),
            RedditFollowedThreadListingDto.serializer(),
        ) { listing -> listing.threadComments().mapTo(hashSetOf()) { it.id } }

    private suspend fun <D, T> read(
        accountStableId: String,
        request: JsonGetRequest,
        deserializer: DeserializationStrategy<D>,
        map: (D) -> T?,
    ): T? = withContext(ioDispatcher) {
        val client = activeAccountRedditClient(
            callFactory = callFactory,
            endpoint = endpoint,
            userAgent = userAgent,
            configuration = configuration,
            accountCoordinator = accountCoordinator,
            accountStableId = accountStableId,
        ) ?: return@withContext null
        when (val result = client.getJson(request = request, deserializer = deserializer)) {
            is NetworkResult.Success -> map(result.value)
            else -> throw CommunityReadFailure(requireNotNull(result.failureDetailsOrNull()))
        }
    }
}

internal const val FOLLOWED_THREAD_COMMENT_LIMIT = 25

internal fun redditThreadCommentsJsonRequest(communityName: String): JsonGetRequest =
    JsonGetRequest(
        pathSegments = listOf("r", communityName.removePrefix("r/"), "comments"),
        queryParameters = listOf("raw_json" to "1", "limit" to "100"),
    )

@Serializable
internal data class RedditFollowedThreadListingDto(val data: RedditFollowedThreadDataDto = RedditFollowedThreadDataDto())

@Serializable
internal data class RedditFollowedThreadDataDto(val children: List<RedditFollowedThreadThingDto> = emptyList())

@Serializable
internal data class RedditFollowedThreadThingDto(
    val kind: String? = null,
    val data: RedditFollowedThreadItemDto = RedditFollowedThreadItemDto(),
)

/** The fields of a post (t3) and a comment (t1) the follow check needs; a "more" has none of them. */
@Serializable
internal data class RedditFollowedThreadItemDto(
    val id: String = "",
    val author: String? = null,
    val title: String = "",
    val body: String = "",
    val subreddit: String = "",
    val permalink: String? = null,
    @SerialName("link_id") val linkId: String? = null,
    @SerialName("parent_id") val parentId: String? = null,
    @SerialName("over_18") val over18: Boolean = false,
    @SerialName("num_comments") val numComments: Long = 0,
    val locked: Boolean = false,
    val archived: Boolean = false,
    @SerialName("removed_by_category") val removedByCategory: String? = null,
)

internal fun List<RedditFollowedThreadListingDto>.toFollowedThread(): FollowedThreadRead? {
    val post = firstOrNull()?.data?.children?.firstOrNull { it.kind == "t3" }?.data ?: return null
    return FollowedThreadRead(
        community = post.subreddit,
        title = post.title,
        author = post.author.orEmpty(),
        permalink = post.permalink,
        nsfw = post.over18,
        commentCount = post.numComments,
        locked = post.locked,
        archived = post.archived,
        removed = post.removedByCategory != null,
        comments = getOrNull(1)?.threadComments().orEmpty(),
    )
}

internal fun RedditFollowedThreadListingDto.threadComments(): List<ThreadComment> =
    data.children.filter { it.kind == "t1" }.mapNotNull { thing ->
        val comment = thing.data
        val postId = comment.linkId?.removePrefix("t3_")?.lowercase()
        if (comment.id.isBlank() || postId.isNullOrBlank()) return@mapNotNull null
        ThreadComment(
            id = comment.id.lowercase(),
            postId = postId,
            parentId = comment.parentId?.takeIf { it.startsWith("t1_") }?.removePrefix("t1_")?.lowercase(),
            author = comment.author.orEmpty(),
            body = comment.body,
        )
    }

/**
 * POSTMENTION02_THE_SEARCH_ASKS_FOR_U_SLASH_NAME_V1: the phrase "u/name" in Reddit's post search,
 * newest first (checked on the Pixel 6: the bare name also matched "thanks to name" and links).
 */
internal fun redditPostMentionSearchJsonRequest(username: String, after: String? = null): JsonGetRequest =
    redditSearchJsonRequest(
        query = "\"u/" + username.trim().removePrefix("/").removePrefix("u/") + "\"",
        request = RepositoryPageRequest(cursor = after, limit = POST_MENTION_SEARCH_LIMIT),
        order = RedditSearchOrder(sort = RedditSearchSort.NEW),
    )

internal fun redditCommunityIconJsonRequest(communityName: String): JsonGetRequest =
    JsonGetRequest(
        pathSegments = listOf("r", communityName.removePrefix("r/"), "about"),
        queryParameters = listOf("raw_json" to "1"),
    )

@Serializable
internal data class RedditCommunityIconAboutDto(
    val data: RedditCommunityIconAboutDataDto = RedditCommunityIconAboutDataDto(),
)

@Serializable
internal data class RedditCommunityIconAboutDataDto(
    @SerialName("community_icon") val communityIcon: String? = null,
    @SerialName("icon_img") val iconImage: String? = null,
    @SerialName("over18") val over18: Boolean = false,
)

/** The community icon, else the old-style icon; none for an NSFW community. */
internal fun RedditCommunityIconAboutDto.iconUrl(): String? {
    if (data.over18) return null
    return sequenceOf(data.communityIcon, data.iconImage)
        .mapNotNull { candidate ->
            candidate?.trim()?.replace("&amp;", "&")?.takeIf { value ->
                val url = value.toHttpUrlOrNull()
                url != null && url.isHttps && url.username.isEmpty() && url.password.isEmpty()
            }
        }
        .firstOrNull()
}

internal fun redditCommunityCommentsJsonRequest(communityName: String): JsonGetRequest =
    JsonGetRequest(
        pathSegments = listOf("r", communityName.removePrefix("r/"), "comments"),
        queryParameters = listOf(
            "raw_json" to "1",
            "limit" to COMMUNITY_NEW_COMMENTS_PAGE_LIMIT.toString(),
        ),
    )

@Serializable
internal data class RedditCommunityCommentsListingDto(
    val data: RedditCommunityCommentsDataDto = RedditCommunityCommentsDataDto(),
)

@Serializable
internal data class RedditCommunityCommentsDataDto(
    val children: List<RedditCommunityCommentThingDto> = emptyList(),
)

@Serializable
internal data class RedditCommunityCommentThingDto(
    val kind: String? = null,
    val data: RedditCommunityCommentDataDto = RedditCommunityCommentDataDto(),
)

@Serializable
internal data class RedditCommunityCommentDataDto(
    val id: String = "",
    val author: String? = null,
    val body: String = "",
    @SerialName("link_title")
    val linkTitle: String? = null,
    val permalink: String? = null,
    @SerialName("over_18")
    val over18: Boolean = false,
)

/** Comments only; one without an id or author (deleted) is left out. */
internal fun RedditCommunityCommentsListingDto.toCommunityComments(): List<CommunityComment> =
    data.children
        .filter { it.kind == null || it.kind == "t1" }
        .mapNotNull { thing ->
            val comment = thing.data
            val author = comment.author?.trim()?.takeIf { it.isNotEmpty() && it != "[deleted]" }
            if (comment.id.isBlank() || author == null) return@mapNotNull null
            CommunityComment(
                id = comment.id,
                author = author,
                body = comment.body,
                postTitle = comment.linkTitle.orEmpty(),
                permalink = comment.permalink,
                nsfw = comment.over18,
            )
        }
