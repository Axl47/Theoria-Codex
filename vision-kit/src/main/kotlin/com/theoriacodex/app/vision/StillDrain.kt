package com.theoriacodex.app.vision

import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import kotlin.time.TimeSource
import kotlinx.coroutines.delay

class StillDrain(
    private val hot: () -> Boolean,
    private val reachable: (Post) -> Boolean = { true },
) {
    suspend fun drain(index: PictureIndex): Boolean {
        val run = StillRun(index)
        while (index.ready.value) {
            if (hot()) return true
            val listed = run.next() ?: return run.held
            val started = TimeSource.Monotonic.markNow()
            val results = run.analyze(listed)
            if (results.isEmpty()) continue
            if (PictureResult.Unavailable in results.values) return index.ready.value
            if (!run.store(results)) return false
            delay(started.elapsedNow())
        }
        return false
    }

    private inner class StillRun(private val index: PictureIndex) {
        private val skipped = HashSet<PostId>()
        private val tried = HashSet<PostId>()
        var held = false
            private set

        suspend fun next(): List<Post>? {
            val listed = index.pending(BATCH, skip = skipped.size).filterNot { it.id in skipped }
            return listed.takeUnless { it.isEmpty() || it.any { post -> post.id in tried } }
        }

        suspend fun analyze(posts: List<Post>): Map<Post, PictureResult> {
            val results = LinkedHashMap<Post, PictureResult>()
            for (post in posts) {
                if (reachable(post)) {
                    val result = index.analyzeStill(post)
                    results[post] = result
                    if (result == PictureResult.Unavailable) break
                } else {
                    skipped += post.id
                    held = true
                }
            }
            return results
        }

        suspend fun store(results: Map<Post, PictureResult>): Boolean {
            results.keys.mapTo(tried) { it.id }
            val (failed, limited) = results.filterValues { it == PictureResult.Unreachable }.keys.partition(reachable)
            if (limited.isNotEmpty()) held = true
            limited.mapTo(skipped) { it.id }
            if (!index.unreachable(failed.map { it.id })) failed.mapTo(skipped) { it.id }
            return index.store(results)
        }
    }

    internal companion object {
        const val BATCH = 8
    }
}
