package com.theoriacodex.app.search.state

import com.theoriacodex.app.feed.CachedFirstPage

val SearchRestorationUiState.allowsScrollPersistence: Boolean
    get() = this is SearchRestorationUiState.Restored && scrollState == null

val SearchRestorationUiState.openScrollRequestId: Long?
    get() = (this as? SearchRestorationUiState.Restored)?.takeIf { it.scrollState != null }?.scrollRequestId

val SearchUiState.canApplyScrollRestoration: Boolean
    get() {
        val request = restoration as? SearchRestorationUiState.Restored ?: return false
        val target = request.scrollState ?: return false
        if (!content.hasExecutedSearch || loadingMore) return false
        if (loading) {
            if (request.onlyFromTop && execution.showingPartialResults) return true
            return execution.request?.cachedFirstPage == CachedFirstPage.SHOWN &&
                target.firstVisibleItemIndex in content.results.indices && content.error == null
        }
        return request.resetToTop || (content.error == null &&
            (target.firstVisibleItemIndex < content.results.size || !content.canLoadMore))
    }

sealed interface ScrollStep {
    data object Wait : ScrollStep
    data class Jump(val requestId: Long, val anchorIndex: Int, val offsetPx: Int) : ScrollStep
    data class Finish(val requestId: Long) : ScrollStep
}

fun SearchUiState.scrollStep(
    anchorVisibilityDecided: Boolean,
    presentedCount: Int,
    gridWasShowingPosts: Boolean,
    gridWasAtTop: Boolean,
): ScrollStep {
    val request = restoration as? SearchRestorationUiState.Restored ?: return ScrollStep.Wait
    val target = request.scrollState ?: return ScrollStep.Wait
    if (!canApplyScrollRestoration) return ScrollStep.Wait
    if (!request.resetToTop && !anchorVisibilityDecided) return ScrollStep.Wait
    val keepsPlace = (request.keepLiveGrid && gridWasShowingPosts) || (request.onlyFromTop && !gridWasAtTop)
    if (presentedCount == 0 || keepsPlace) {
        return ScrollStep.Finish(request.scrollRequestId)
    }
    return ScrollStep.Jump(
        request.scrollRequestId, target.firstVisibleItemIndex, target.firstVisibleItemOffsetPx.coerceAtLeast(0),
    )
}

fun SearchUiState.scrollStepAfterJump(reachedTarget: Boolean, canScrollForward: Boolean): ScrollStep {
    val request = restoration as? SearchRestorationUiState.Restored ?: return ScrollStep.Wait
    return if (reachedTarget || canScrollForward || !content.canLoadMore) {
        ScrollStep.Finish(request.scrollRequestId)
    } else {
        ScrollStep.Wait
    }
}
