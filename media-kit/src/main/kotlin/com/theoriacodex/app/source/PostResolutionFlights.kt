package com.theoriacodex.app.source

import com.theoriacodex.domain.coroutines.SharedFlights
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

class PostResolutionFlights(
    private val credentialScope: (SourceKey) -> String? = { null },
    private val now: () -> Long = { System.nanoTime() / NANOS_PER_MILLI },
) {
    private data class FlightKey(val postId: PostId, val scope: String?, val generation: Long)
    private class Resolved(val post: Post, val scope: String, val atMs: Long)

    private val flights = SharedFlights<FlightKey, Post?>()
    private val lock = Any()
    private val resolved = object : LinkedHashMap<PostId, Resolved>(RESOLVED_CAPACITY, LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<PostId, Resolved>) = size > RESOLVED_CAPACITY
    }
    private val ahead = ConcurrentHashMap<FlightKey, Deferred<Post?>>()
    private var generation = 0L

    suspend fun resolve(postId: PostId, fetch: suspend () -> Post?): Post? {
        val key = keyFor(postId)
        return cached(key) ?: share(key, fetch)
    }

    suspend fun resolveWithin(postId: PostId, waitMs: Long, scope: CoroutineScope, fetch: suspend () -> Post?): Post? {
        val key = keyFor(postId)
        cached(key)?.let { return it }
        val request = ahead[key] ?: scope.async(start = CoroutineStart.LAZY) {
            runCatchingPreservingCancellation { share(key, fetch) }.getOrNull()
        }.let { started ->
            ahead.putIfAbsent(key, started)?.also { started.cancel() } ?: started.also {
                it.invokeOnCompletion { ahead.remove(key, started) }
                it.start()
            }
        }
        val post = withTimeoutOrNull(waitMs) { request.await() } ?: return null
        return post.takeIf { keyFor(postId) == key }
    }

    fun cached(postId: PostId): Post? = cached(keyFor(postId))

    fun forget(postId: PostId) {
        synchronized(lock) {
            generation++
            resolved.remove(postId)
        }
        ahead.keys.removeIf { key -> key.postId == postId }
    }

    private fun keyFor(postId: PostId): FlightKey {
        val scope = credentialScope(postId.source)
        return FlightKey(postId, scope, synchronized(lock) { generation })
    }

    private suspend fun share(key: FlightKey, fetch: suspend () -> Post?): Post? = flights.share(key) {
        fetch()?.also { post -> if (post.id == key.postId) remember(key, post) }
    }

    private fun cached(key: FlightKey): Post? {
        val scope = key.scope ?: return null
        synchronized(lock) {
            val entry = resolved[key.postId] ?: return null
            if (now() - entry.atMs <= RESOLVED_TTL_MS && entry.scope == scope) return entry.post
            resolved.remove(key.postId)
            return null
        }
    }

    private fun remember(key: FlightKey, post: Post) {
        val scope = key.scope ?: return
        val current = credentialScope(key.postId.source)
        synchronized(lock) {
            if (generation == key.generation && current == scope) resolved[key.postId] = Resolved(post, scope, now())
        }
    }
}

fun builtInCredentialScope(credentialRevision: () -> Long): (SourceKey) -> String? = { source ->
    if (source in SourceKey.builtIns) "revision-${credentialRevision()}" else null
}

internal const val RESOLVED_TTL_MS = 3 * 60_000L
private const val RESOLVED_CAPACITY = 128
private const val LOAD_FACTOR = 0.75f
private const val NANOS_PER_MILLI = 1_000_000L
