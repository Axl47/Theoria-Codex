package com.theoriacodex.app.recommend

import com.theoriacodex.app.codex.codexVisualEvidence
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.vision.PictureLikeness
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal suspend fun ForYouLane.tasteOrdered(
    likeness: PictureLikeness,
    posts: List<Post>,
    bound: suspend () -> Unit = { delay(TASTE_BOUND_MS) },
    eligible: (Post) -> Boolean = { true },
): List<Post> {
    val codexId = codexId?.takeIf(ProfileLibraryIds::holdsItems) ?: return posts
    val scored = mutableListOf<Pair<Post, Double>>()
    coroutineScope {
        val scoring = launch(start = CoroutineStart.LAZY) {
            for (post in posts.filter(eligible).take(TASTE_POSTS)) {
                val score = runCatchingPreservingCancellation { likeness.saveLikeness(listOf(post), analyse = true, setOf(codexId)) }
                    .getOrNull()?.let(::codexVisualEvidence)?.get(codexId)
                if (score != null) scored += post to score
            }
        }
        val limit = launch(start = CoroutineStart.UNDISPATCHED) {
            bound()
            scoring.cancel()
        }
        scoring.join()
        limit.cancel()
    }
    if (scored.isEmpty()) return posts
    val ordered = scored.sortedByDescending { it.second }.map { it.first }
    val placed = ordered.mapTo(mutableSetOf(), Post::id)
    return ordered + posts.filterNot { it.id in placed }
}

private const val TASTE_POSTS = 12
internal const val TASTE_BOUND_MS = 6_000L
