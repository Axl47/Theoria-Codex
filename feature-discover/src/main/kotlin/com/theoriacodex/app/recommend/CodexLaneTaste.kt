package com.theoriacodex.app.recommend

import com.theoriacodex.app.codex.codexVisualEvidence
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.vision.PictureLikeness
import kotlinx.coroutines.withTimeoutOrNull

internal suspend fun ForYouLane.tasteOrdered(
    likeness: PictureLikeness,
    posts: List<Post>,
    boundMs: Long = TASTE_BOUND_MS,
): List<Post> {
    val codexId = codexId ?: return posts
    val judged = posts.take(TASTE_POSTS)
    val evidence = withTimeoutOrNull(boundMs) {
        judged.map { post ->
            runCatchingPreservingCancellation { likeness.saveLikeness(listOf(post), analyse = true, setOf(codexId)) }
                .getOrNull()?.let(::codexVisualEvidence)?.get(codexId)
        }
    } ?: return posts
    val scored = judged.zip(evidence).mapNotNull { (post, score) -> score?.let { post to it } }
    if (scored.isEmpty()) return posts
    val ordered = scored.sortedByDescending { it.second }.map { it.first }
    val placed = ordered.mapTo(mutableSetOf(), Post::id)
    return ordered + posts.filterNot { it.id in placed }
}

private const val TASTE_POSTS = 12
internal const val TASTE_BOUND_MS = 6_000L
