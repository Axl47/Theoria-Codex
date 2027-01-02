package com.theoriacodex.app.search

import com.theoriacodex.app.feed.FeedCursor
import com.theoriacodex.app.search.state.SearchSourceScope
import com.theoriacodex.app.search.state.emptySearchQuery
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SourceKey

fun searchContinuation(
    more: Boolean,
    query: Query = emptySearchQuery(),
    sourceScope: SearchSourceScope = SearchSourceScope.fromQuery(query),
) = SearchContinuation(
    executionKey = searchExecutionKey(query, sourceScope),
    sourceScope = sourceScope,
    enabledSources = emptySet(),
    availableSources = emptyList(),
    cursor = FeedCursor(query, pageTokens = mapOf(SourceKey.PIXIV to "next".takeIf { more })),
)
