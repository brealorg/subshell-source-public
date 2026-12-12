package io.github.brealorg.subshell.ui.state

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.brealorg.subshell.communityposts.FollowedPost
import io.github.brealorg.subshell.data.account.PostFollowPhase
import io.github.brealorg.subshell.data.account.PostFollowRequest
import io.github.brealorg.subshell.data.account.PostFollowUiState
import io.github.brealorg.subshell.data.account.normalizePostFollowFullname
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.ui.postFollowDesiredState
import io.github.brealorg.subshell.ui.postFollowTargetControlEnabled
import io.github.brealorg.subshell.ui.queuedPostFollowFollowUp

/**
 * Post follows of an authenticated account: unknown until acknowledged or
 * touched, then the optimistic override, rollback, one in-flight target at
 * a time with the same target's last intent queued, and the requester
 * MainActivity sets. [synchronizePostFollowState] reconciles the follow
 * flow's phases (success keeps or sends the queued follow-up, failure
 * rolls back, another account clears). A local account cannot follow.
 * Extracted verbatim from SubshellState, which holds one instance and
 * forwards its public API to it; account switch and session sync call
 * [clearAuthenticatedPostFollowState]. Behaviour is unchanged.
 */
internal class PostFollowState(
    private val activeAccountIdProvider: () -> String,
    private val activeAccountIsAuthenticatedProvider: () -> Boolean,
) {
    private val activeAccountId: String
        get() = activeAccountIdProvider()
    private val activeAccountIsAuthenticated: Boolean
        get() = activeAccountIsAuthenticatedProvider()

    // FOLLOWPOST01A1B_ACCOUNT_SCOPED_ACKNOWLEDGED_STATE_V1
    private val authenticatedPostFollowOverrides =
        mutableStateMapOf<String, Boolean>()
    private val authenticatedPostFollowRollback =
        mutableMapOf<String, Boolean?>()
    private val authenticatedPostFollowQueuedDesired =
        mutableStateMapOf<String, Boolean>()
    private var authenticatedPostFollowInFlight by
        mutableStateOf<String?>(null)
    private var followedPostsAccount: String? = null

    /** FOLLOWTHREAD01_A_FOLLOWED_POST_IS_KEPT_ON_THE_PHONE_V1: what FollowedPostStore holds. */
    var followedPosts by mutableStateOf<List<FollowedPost>>(emptyList())
        private set
    private var requestAuthenticatedPostFollow:
        (PostFollowRequest) -> Unit = {}

    fun postFollowControlEnabled(post: Post): Boolean = postFollowControlEnabled(post.id)

    fun postFollowControlEnabled(postId: String): Boolean {
        if (!activeAccountIsAuthenticated) return false
        val postFullname = runCatching {
            normalizePostFollowFullname(postId)
        }.getOrNull() ?: return false
        return postFollowTargetControlEnabled(
            activeAccountIsAuthenticated = activeAccountIsAuthenticated,
            inFlightFullname = authenticatedPostFollowInFlight,
            targetFullname = postFullname,
        )
    }

    fun setAuthenticatedPostFollowRequester(
        requester: (PostFollowRequest) -> Unit,
    ) {
        requestAuthenticatedPostFollow = requester
    }

    fun effectivePostFollowed(post: Post): Boolean? {
        if (!activeAccountIsAuthenticated) return null
        val postFullname = runCatching {
            normalizePostFollowFullname(post.id)
        }.getOrNull() ?: return null
        return knownFollowed(postFullname)
    }

    private fun knownFollowed(postFullname: String): Boolean? =
        authenticatedPostFollowOverrides[postFullname]
            ?: true.takeIf {
                followedPostsAccount == activeAccountId && followedPosts.any { "t3_" + it.postId == postFullname }
            }

    /**
     * The stored list, read again after every change. A post that left it ("Stop following" in its
     * notification) is no longer shown as followed, unless a write of the reader's is on its way.
     */
    fun noteFollowedPosts(accountStableId: String, posts: List<FollowedPost>) {
        if (accountStableId != activeAccountId) return
        if (followedPostsAccount == accountStableId) {
            (followedPosts.map { "t3_" + it.postId } - posts.map { "t3_" + it.postId }.toSet())
                .filter { it != authenticatedPostFollowInFlight && authenticatedPostFollowOverrides[it] == true }
                .forEach { authenticatedPostFollowOverrides[it] = false }
        }
        followedPostsAccount = accountStableId
        followedPosts = posts
    }

    fun unfollowPost(postId: String) {
        val postFullname = runCatching { normalizePostFollowFullname(postId) }.getOrNull() ?: return
        if (knownFollowed(postFullname) == true) toggle(postFullname)
    }

    fun togglePostFollow(post: Post) {
        toggle(runCatching { normalizePostFollowFullname(post.id) }.getOrNull() ?: return)
    }

    private fun toggle(postFullname: String) {
        if (!activeAccountIsAuthenticated) return

        val currentInFlight = authenticatedPostFollowInFlight
        if (
            currentInFlight != null &&
            currentInFlight != postFullname
        ) {
            return
        }

        val targetFollowed =
            postFollowDesiredState(knownFollowed(postFullname))

        if (currentInFlight == postFullname) {
            authenticatedPostFollowOverrides[postFullname] =
                targetFollowed
            authenticatedPostFollowQueuedDesired[postFullname] =
                targetFollowed
            return
        }

        authenticatedPostFollowRollback[postFullname] =
            authenticatedPostFollowOverrides[postFullname]
        authenticatedPostFollowOverrides[postFullname] =
            targetFollowed
        authenticatedPostFollowInFlight = postFullname

        requestAuthenticatedPostFollow(
            PostFollowRequest(
                accountStableId = activeAccountId,
                postFullname = postFullname,
                followed = targetFollowed,
            ),
        )
    }

    fun synchronizePostFollowState(
        postFollowState: PostFollowUiState,
    ) {
        if (!activeAccountIsAuthenticated) {
            clearAuthenticatedPostFollowState()
            return
        }

        if (
            postFollowState.accountStableId != null &&
            postFollowState.accountStableId != activeAccountId
        ) {
            clearAuthenticatedPostFollowState()
            return
        }

        val postFullname =
            postFollowState.postFullname ?: return
        val followed =
            postFollowState.followed ?: return

        when (postFollowState.phase) {
            PostFollowPhase.SENDING,
            PostFollowPhase.AUTHORIZATION_REQUIRED,
            PostFollowPhase.AUTHORIZING,
            PostFollowPhase.AWAITING_CALLBACK,
            -> {
                if (
                    !authenticatedPostFollowRollback.containsKey(
                        postFullname,
                    )
                ) {
                    authenticatedPostFollowRollback[postFullname] =
                        authenticatedPostFollowOverrides[postFullname]
                }

                authenticatedPostFollowOverrides[postFullname] =
                    authenticatedPostFollowQueuedDesired[postFullname]
                        ?: followed

                authenticatedPostFollowInFlight = postFullname
            }

            PostFollowPhase.SUCCEEDED -> {
                val queuedDesired =
                    authenticatedPostFollowQueuedDesired.remove(
                        postFullname,
                    )

                val queuedFollowUp =
                    queuedPostFollowFollowUp(
                        acknowledgedFollowed = followed,
                        queuedDesiredFollowed = queuedDesired,
                    )

                if (queuedFollowUp != null) {
                    authenticatedPostFollowRollback[postFullname] =
                        followed
                    authenticatedPostFollowOverrides[postFullname] =
                        queuedFollowUp
                    authenticatedPostFollowInFlight =
                        postFullname

                    requestAuthenticatedPostFollow(
                        PostFollowRequest(
                            accountStableId = activeAccountId,
                            postFullname = postFullname,
                            followed = queuedFollowUp,
                        ),
                    )
                } else {
                    authenticatedPostFollowOverrides[postFullname] =
                        followed
                    authenticatedPostFollowRollback.remove(
                        postFullname,
                    )
                    if (
                        authenticatedPostFollowInFlight ==
                        postFullname
                    ) {
                        authenticatedPostFollowInFlight = null
                    }
                }
            }

            PostFollowPhase.FAILED -> {
                authenticatedPostFollowQueuedDesired.remove(
                    postFullname,
                )

                if (
                    authenticatedPostFollowRollback.containsKey(
                        postFullname,
                    )
                ) {
                    val previous =
                        authenticatedPostFollowRollback.remove(
                            postFullname,
                        )

                    if (previous == null) {
                        authenticatedPostFollowOverrides.remove(
                            postFullname,
                        )
                    } else {
                        authenticatedPostFollowOverrides[postFullname] =
                            previous
                    }
                }

                if (
                    authenticatedPostFollowInFlight ==
                    postFullname
                ) {
                    authenticatedPostFollowInFlight = null
                }
            }

            PostFollowPhase.IDLE -> Unit
        }
    }

    // RECREATE02_SETTLED_HIDES_AND_FOLLOWS_SURVIVE_RECREATION_V1 (#241): only
    // follows Reddit confirmed (none in flight, none with a queued intent).
    internal fun settledFollowOverridesForSnapshot(): Map<String, Boolean> =
        authenticatedPostFollowOverrides.filterKeys { target ->
            target != authenticatedPostFollowInFlight && target !in authenticatedPostFollowQueuedDesired
        }

    internal fun restoreSettledFollowOverrides(overrides: Map<String, Boolean>) {
        if (!activeAccountIsAuthenticated) return
        authenticatedPostFollowOverrides.putAll(overrides)
    }

    fun clearAuthenticatedPostFollowState() {
        authenticatedPostFollowOverrides.clear()
        authenticatedPostFollowRollback.clear()
        authenticatedPostFollowQueuedDesired.clear()
        authenticatedPostFollowInFlight = null
        followedPostsAccount = null
        followedPosts = emptyList()
    }
}
