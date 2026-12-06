package com.theoriacodex.app.recommend

import com.theoriacodex.app.codex.FOLLOWED_CODEX_ID
import com.theoriacodex.app.codex.SAVED_SEARCHES_CODEX_ID
import com.theoriacodex.app.codex.codexVisualEvidence
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.vision.PictureLikeness
import kotlinx.coroutines.withTimeoutOrNull

internal suspend fun ForYouLane.tasteOrdered(
    likeness: PictureLikeness,
    posts: List<Post>,
    boundMs: Long = TASTE_BOUND_MS,
    eligible: (Post) -> Boolean = { true },
): List<Post> {
    val codexId = codexId?.takeUnless { it == FOLLOWED_CODEX_ID || it == SAVED_SEARCHES_CODEX_ID } ?: return posts
    val scored = mutableListOf<Pair<Post, Double>>()
    withTimeoutOrNull(boundMs) {
        for (post in posts.filter(eligible).take(TASTE_POSTS)) {
            val score = runCatchingPreservingCancellation { likeness.saveLikeness(listOf(post), analyse = true, setOf(codexId)) }
                .getOrNull()?.let(::codexVisualEvidence)?.get(codexId)
            if (score != null) scored += post to score
        }
    }
    if (scored.isEmpty()) return posts
    val ordered = scored.sortedByDescending { it.second }.map { it.first }
    val placed = ordered.mapTo(mutableSetOf(), Post::id)
    return ordered + posts.filterNot { it.id in placed }
}

private const val TASTE_POSTS = 12
internal const val TASTE_BOUND_MS = 6_000L
