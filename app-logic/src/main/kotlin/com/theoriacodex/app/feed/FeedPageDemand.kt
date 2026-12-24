package com.theoriacodex.app.feed

data class FeedPageDemandInput(
    val contextKey: String,
    val completedGeneration: Long,
    val canonicalCount: Int,
    val visibleCount: Int,
    val canLoadMore: Boolean,
    val hasLocalFilters: Boolean = false,
    val ready: Boolean = true,
    val refreshing: Boolean = false,
    val paging: Boolean = false,
    val failed: Boolean = false,
    val durationsBlockPaging: Boolean = false,
    val lastVisibleCanonicalIndex: Int? = null,
    val atVisibleEnd: Boolean = false,
    val scrolling: Boolean = false,
    val requiredCanonicalIndex: Int? = null,
)

data class FeedPageDemandResult(
    val loadNextPage: Boolean = false,
    val showContinue: Boolean = false,
)

class FeedPageDemand(
    private val automaticPageLimit: Int = 3,
    private val minimumVisiblePosts: Int = 12,
) {
    init {
        require(automaticPageLimit > 0)
        require(minimumVisiblePosts > 0)
    }

    private var contextKey: String? = null
    private var requestedGeneration: Long? = null
    private var automaticPages = 0
    private var failedGeneration: Long? = null
    private var wasRefreshing = false
    private var wasScrolling = false
    private var previousScrollAnchor: Int? = null

    fun continueLoading() {
        automaticPages = 0
    }

    fun update(input: FeedPageDemandInput): FeedPageDemandResult {
        reconcileContextAndViewport(input)

        if (input.failed) failedGeneration = input.completedGeneration
        if (!input.ready || input.refreshing || input.paging) return FeedPageDemandResult()
        if (failedGeneration == input.completedGeneration) return FeedPageDemandResult()
        failedGeneration = null
        requestedGeneration?.let { requested ->
            if (requested == input.completedGeneration) return FeedPageDemandResult()
            requestedGeneration = null
        }
        if (!input.canLoadMore || input.durationsBlockPaging) return FeedPageDemandResult()

        val needsRestorationTarget = input.requiredCanonicalIndex?.let { it >= input.canonicalCount } == true
        if (!needsRestorationTarget) {
            if (!viewportWantsPage(input)) return FeedPageDemandResult()
            if (automaticPages >= automaticPageLimit) return FeedPageDemandResult(showContinue = true)
            automaticPages += 1
        }
        requestedGeneration = input.completedGeneration
        return FeedPageDemandResult(loadNextPage = true)
    }

    private fun viewportWantsPage(input: FeedPageDemandInput): Boolean {
        val nearCanonicalEnd = input.lastVisibleCanonicalIndex?.let { index ->
            input.canonicalCount > 0 && index >= ((input.canonicalCount - 1) * PREFETCH_RATIO).toInt()
        } == true
        return nearCanonicalEnd || input.canonicalCount == 0 ||
            (input.hasLocalFilters && (input.visibleCount < minimumVisiblePosts || input.atVisibleEnd))
    }
    private fun reconcileContextAndViewport(input: FeedPageDemandInput) {
        if (input.contextKey != contextKey || (input.refreshing && !wasRefreshing)) {
            contextKey = input.contextKey
            requestedGeneration = null
            automaticPages = 0
            failedGeneration = null
        }
        val advancedWhileScrolling = input.scrolling && (
            !wasScrolling || input.lastVisibleCanonicalIndex?.let { anchor ->
                previousScrollAnchor?.let { anchor > it } ?: false
            } == true
        )
        if (advancedWhileScrolling) automaticPages = 0
        wasRefreshing = input.refreshing
        wasScrolling = input.scrolling
        previousScrollAnchor = input.lastVisibleCanonicalIndex

    }

}

private const val PREFETCH_RATIO = 0.7
