package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.PostId

class CardMarks(
    private val copies: Map<PostId, Set<PostId>>,
    private val news: Set<String>,
    private val seen: Set<String> = emptySet(),
    private val mirrors: Map<PostId, Set<PostId>> = emptyMap(),
) {
    private fun group(card: PostId): Sequence<String> = (sequenceOf(card) + copies[card].orEmpty()).map(PostId::markKey)

    fun tracked(card: PostId): Boolean = group(card).any { it in news }

    fun isNew(card: PostId): Boolean =
        tracked(card) && group(card).none { it in seen } && mirrors[card].orEmpty().none { it.markKey() in seen }

    fun newCards(cards: Iterable<PostId>): Set<PostId> = cards.filterTo(HashSet(), ::isNew)

    fun newCount(cards: Iterable<PostId>): Int {
        val loaded = cards.flatMapTo(HashSet()) { group(it).asIterable() }
        return cards.count(::isNew) + news.count { it !in loaded && it !in seen }
    }
}
