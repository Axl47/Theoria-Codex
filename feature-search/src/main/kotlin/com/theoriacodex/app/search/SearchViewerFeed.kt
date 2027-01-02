package com.theoriacodex.app.search

import com.theoriacodex.app.related.RelatedPostsDiagnostics
import com.theoriacodex.app.related.RelatedPostsLoading
import com.theoriacodex.app.related.RelatedPostsRouteController
import com.theoriacodex.app.related.ViewerFeedSnapshot
import com.theoriacodex.app.related.retainedLikedPostIds
import com.theoriacodex.app.search.state.SearchRequestKind
import com.theoriacodex.app.search.state.SearchUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow

internal fun searchRelatedPosts(
    scope: CoroutineScope,
    loader: RelatedPostsLoading,
    mutableState: MutableStateFlow<SearchUiState>,
    relatedDiagnostics: RelatedPostsDiagnostics,
) = RelatedPostsRouteController(
    scope = scope,
    loader = loader,
    currentState = { mutableState.value.relatedPosts },
    canonicalPosts = { mutableState.value.content.results },
    promotePost = { post, insertionIndex ->
        val current = mutableState.value
        mutableState.value = current.copy(
            content = current.content.copy(
                cards = current.content.cards.inserting(post, insertionIndex),
                displayVersion = current.content.displayVersion + 1,
            ),
        )
    },
    updateState = { related ->
        relatedDiagnostics.record("state updated", related)
        mutableState.value = mutableState.value.copy(relatedPosts = related)
    },
    onClear = { state, reason -> relatedDiagnostics.record("clear: $reason", state) },
    copies = { mutableState.value.content.cards.copies },
)

internal fun SearchUiState.viewerFeed() = ViewerFeedSnapshot(
    queryHash = query.appliedQueryHash.takeIf(String::isNotBlank),
    results = content.results,
    canLoadMore = content.canLoadMore,
    loadingMore = loadingMore,
    pageFailed = !loadingMore && content.error?.requestKind == SearchRequestKind.PAGE,
    loadGeneration = execution.lastCompletedRequestId ?: 0L,
    retainedLikedPostIds = relatedPosts.retainedLikedPostIds,
    relatedPosts = relatedPosts,
    folded = content.cards.folded,
    copies = content.cards.copies,
)
