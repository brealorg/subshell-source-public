package io.github.brealorg.subshell.data.auth

import io.github.brealorg.subshell.model.Post

// ISSUE239_NEW_POSTS_IN_A_WATCHED_COMMUNITY_V1 (owner 2026-10-21): the newest
// posts of a community the reader watches, newest first, for the background
// check; null means the read failed or the account may not read it now.
internal interface AuthenticatedRedditCommunityNewPostsLoader {
    suspend fun load(accountStableId: String, communityName: String): List<Post>?

    /** ISSUE239_NEW_COMMENTS_IN_A_WATCHED_COMMUNITY_V1: the community's newest comments, newest first. */
    suspend fun loadComments(accountStableId: String, communityName: String): List<CommunityComment>? = null

    /**
     * ISSUE316_THE_COMMUNITY_ICON_IS_THE_LARGE_ICON_V1: the community's icon
     * (an HTTPS URL), or null when it has none, is NSFW, or the read failed.
     */
    suspend fun loadIconUrl(accountStableId: String, communityName: String): String? = null

    /**
     * POSTMENTION01_A_POST_THAT_NAMES_YOU_IS_FOUND_V1: Reddit's newest posts matching [username] in a
     * search (title and text), newest first; null when this account cannot read now.
     */
    suspend fun loadPostMentions(accountStableId: String, username: String, after: String? = null): PostMentionSearchPage? = null

    /** FOLLOWTHREAD01: a thread's post and its newest top-level comments. */
    suspend fun loadFollowedThread(accountStableId: String, postId: String): FollowedThreadRead? = null

    /** FOLLOWTHREAD01: the community's newest comments with the post and parent each belongs to. */
    suspend fun loadThreadComments(accountStableId: String, communityName: String): List<ThreadComment>? = null

    /** FOLLOWTHREAD01: the bare ids of [username]'s newest comments. */
    suspend fun loadOwnCommentIds(accountStableId: String, username: String): Set<String>? = null
}

/** A thread's post as a New read of it gives it, with the newest top-level comments. */
internal data class FollowedThreadRead(
    val community: String,
    val title: String,
    val author: String,
    val permalink: String?,
    val nsfw: Boolean,
    val commentCount: Long,
    val locked: Boolean,
    val archived: Boolean,
    val removed: Boolean,
    val comments: List<ThreadComment>,
)

/** A comment with its place in a thread; ids are bare (no t1_/t3_). */
internal data class ThreadComment(
    val id: String,
    val postId: String,
    /** The comment it answers, or null for a top-level comment. */
    val parentId: String?,
    val author: String,
    val body: String,
) {
    val topLevel: Boolean get() = parentId == null
}

/** A comment from a community's comment stream, with what a notification needs. */
internal data class CommunityComment(
    /** The comment's id, with or without the t1_ prefix. */
    val id: String,
    val author: String,
    val body: String,
    val postTitle: String,
    /** The comment's own permalink (/r/x/comments/post/title/comment/). */
    val permalink: String?,
    /** The post it belongs to is NSFW. */
    val nsfw: Boolean,
)

/** One small New page per check: enough to notice what arrived in 15 minutes. */
internal const val COMMUNITY_NEW_POSTS_PAGE_LIMIT = 10

/** POSTMENTION02: one page of the search and the cursor of the next. */
internal data class PostMentionSearchPage(val posts: List<Post>, val after: String?)

/** POSTMENTION01: one New page of the search for the account's name per check. */
internal const val POST_MENTION_SEARCH_LIMIT = 25

/** Comments come faster than posts; one page of the community's comment stream. */
internal const val COMMUNITY_NEW_COMMENTS_PAGE_LIMIT = 25

/**
 * NOTIFAUDIT01_A_FAILED_COMMUNITY_READ_IS_A_FAILURE_V1 (code review 2026-11-24): a read that
 * reached Reddit and failed (HTTP, transport, protocol). The loaders returned null for it, so the
 * background check neither recorded it nor tried again; null now means only "this account cannot
 * read now" (not active, another grant).
 */
internal class CommunityReadFailure(val details: io.github.brealorg.subshell.data.error.FailureDetails) :
    Exception("community read failed")
