package com.theoriacodex.app.search.state

import com.theoriacodex.domain.model.Post

fun SearchUiState.withResolvedPosts(queryHash: String, posts: List<Post>): SearchUiState {
    if (query.appliedQueryHash != queryHash) return this
    val cards = content.cards.refreshedBy(posts)
    if (cards == content.cards) return this
    return copy(content = content.copy(cards = cards, displayVersion = content.displayVersion + 1))
}
