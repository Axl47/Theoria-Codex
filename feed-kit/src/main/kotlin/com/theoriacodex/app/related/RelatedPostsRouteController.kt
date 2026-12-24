package com.theoriacodex.app.related

import com.theoriacodex.domain.coroutines.runCatchingUnlessCallerCancelled
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.withCopies
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

class RelatedPostsRouteController(
    private val scope: CoroutineScope,
    private val loader: RelatedPostsLoading,
    private val currentState: () -> RelatedPostsUiState,
    private val canonicalPosts: () -> List<Post>,
    private val promotePost: (post: Post, insertionIndex: Int) -> Unit = { _, _ -> },
    private val updateState: (RelatedPostsUiState) -> Unit,
    private val requestTimeoutMs: Long = DEFAULT_RELATED_POSTS_TIMEOUT_MS,
    private val onClear: (RelatedPostsUiState, String) -> Unit = { _, _ -> },
    private val copies: () -> Map<PostId, Set<PostId>> = { emptyMap() },
) {
    init {
        require(requestTimeoutMs > 0L) { "Related-post timeout must be positive" }
    }

    private var job: Job? = null
    private var nextGeneration = 0L

    fun onLikeCommitted(post: Post, outcome: LikeToggleOutcome) {
        if (outcome == LikeToggleOutcome.UNLIKED) {
            val updated = currentState().clearIfSeed(post.id)
            if (updated !== currentState()) {
                onClear(currentState(), "seed unliked")
                cancelJob("Related-post seed unliked")
                updateState(updated)
            }
            return
        }
        show(post)
    }

    fun show(post: Post) {
        if (!loader.supports(post.id.source)) return
        val current = currentState()
        val posts = canonicalPosts()
        val onShelf = current.availablePages.any { page -> page.posts.any { candidate -> candidate.id == post.id } }
        val group = if (onShelf) setOf(post.id) else setOf(post.id).withCopies(copies())
        val canonicalIndex = posts.indexOfFirst { candidate -> candidate.id in group }
        if (canonicalIndex >= 0) {
            launch(post, canonicalIndex, ancestorSeedPostIds = group - post.id)
            return
        }
        if (!onShelf) return

        val anchor = current.requestOrNull?.anchorCanonicalIndex ?: return
        val retainedPages = current.withoutPost(post.id).availablePages
        promotePost(post, anchor + 1)
        val joined = copies()[post.id].orEmpty()
        launch(post, if (joined.isEmpty()) anchor + 1 else anchor, retainedPages, joined + current.retainedLikedPostIds)
    }

    fun retry() {
        val request = currentState().requestOrNull ?: return
        launch(request.seed, request.anchorCanonicalIndex, currentState().availablePages, request.ancestorSeedPostIds)
    }

    fun showPreviousPage() {
        val current = currentState()
        updateState(current.selectPage(current.currentPageIndex - 1))
    }

    fun showNextPage() {
        val current = currentState()
        updateState(current.selectPage(current.currentPageIndex + 1))
    }

    fun clear(reason: String = "dismissed") {
        cancelJob("Related-post shelf cleared: $reason")
        if (currentState() != RelatedPostsUiState.Idle) {
            onClear(currentState(), reason)
            updateState(RelatedPostsUiState.Idle)
        }
    }

    private fun launch(
        seed: Post,
        anchorCanonicalIndex: Int,
        retainedPages: List<RelatedPostsPage> = emptyList(),
        ancestorSeedPostIds: Set<PostId> = emptySet(),
    ) {
        cancelJob("Related-post request replaced")
        val loading = currentState().begin(
            seed = seed,
            anchorCanonicalIndex = anchorCanonicalIndex,
            generation = ++nextGeneration,
            retainedPages = retainedPages,
            ancestorSeedPostIds = ancestorSeedPostIds,
        )
        updateState(loading)
        job = scope.launch {
            runCatchingUnlessCallerCancelled {
                val incoming = withTimeout(requestTimeoutMs) { loader.load(seed) }
                updateState(
                    currentState().complete(
                        request = loading.request,
                        incoming = incoming,
                        canonicalPostIds = canonicalPosts().mapTo(mutableSetOf(), Post::id).withCopies(copies()),
                    )
                )
            }.onFailure { error ->
                val message = if (error is TimeoutCancellationException) "Related posts timed out. Try again." else error.message.orEmpty()
                updateState(currentState().fail(loading.request, message))
            }
        }
    }

    private fun cancelJob(reason: String) {
        job?.cancel(CancellationException(reason))
        job = null
    }
}

internal const val DEFAULT_RELATED_POSTS_TIMEOUT_MS = 15_000L
