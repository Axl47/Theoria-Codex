package com.theoriacodex.app.codex

import com.theoriacodex.data.repository.markKey
import com.theoriacodex.domain.model.PostId

class CardMarks(
    private val copies: Map<PostId, Set<PostId>>,
    private val news: Set<String> = emptySet(),
    private val seen: Set<String> = emptySet(),
) {
    private fun group(card: PostId): Sequence<String> = (sequenceOf(card) + copies[card].orEmpty()).map(PostId::markKey)

    fun tracked(card: PostId): Boolean = group(card).any { it in news }

    fun isNew(card: PostId): Boolean = tracked(card) && group(card).none { it in seen }

    fun widen(ids: Set<PostId>): Set<PostId> = ids + ids.flatMap { copies[it].orEmpty() }

    fun newCount(cards: Iterable<PostId>): Int {
        val loaded = cards.flatMapTo(HashSet()) { group(it).asIterable() }
        return cards.count(::isNew) + news.count { it !in loaded && it !in seen }
    }
}
