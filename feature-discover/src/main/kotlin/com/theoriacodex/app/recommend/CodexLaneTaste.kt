package com.theoriacodex.app.recommend

import com.theoriacodex.app.codex.codexVisualEvidence
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.domain.coroutines.mapConcurrent
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.vision.DescriptionSearch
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
    descriptions: DescriptionSearch = DescriptionSearch.None,
): List<Post> {
    val sentence = codexName?.takeIf { mood }
    val codexId = codexId?.takeIf { sentence != null || ProfileLibraryIds.holdsItems(it) } ?: return posts
    if (sentence != null && !descriptions.ready.value) return posts
    suspend fun score(post: Post): Double? =
        if (sentence != null) descriptions.fit(sentence, post)?.toDouble()
        else likeness.saveLikeness(listOf(post), analyse = true, setOf(codexId))?.let(::codexVisualEvidence)?.get(codexId)
    val scored = mutableListOf<Pair<Post, Double>>()
    coroutineScope {
        val scoring = launch(start = CoroutineStart.LAZY) {
            posts.filter(eligible).take(if (mood) MOOD_POSTS else TASTE_POSTS).mapConcurrent(if (mood) MOOD_POSTS else 1) { post ->
                runCatchingPreservingCancellation { score(post) }.getOrNull()?.let { scored += post to it }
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
private const val MOOD_POSTS = 24
internal const val TASTE_BOUND_MS = 6_000L
