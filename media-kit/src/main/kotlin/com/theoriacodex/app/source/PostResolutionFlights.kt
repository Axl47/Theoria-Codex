package com.theoriacodex.app.source

import com.theoriacodex.domain.coroutines.SharedFlights
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

class PostResolutionFlights(
    private val credentialScope: (SourceKey) -> String? = { null },
    private val now: () -> Long = { System.nanoTime() / NANOS_PER_MILLI },
) {
    private data class FlightKey(val postId: PostId, val scope: String?)
    private class Resolved(val post: Post, val scope: String, val atMs: Long)
    private class Ahead(val scope: String?, val request: Deferred<Post?>)

    private val flights = SharedFlights<FlightKey, Post?>()
    private val lock = Any()
    private val resolved = object : LinkedHashMap<PostId, Resolved>(RESOLVED_CAPACITY, LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<PostId, Resolved>) = size > RESOLVED_CAPACITY
    }
    private val ahead = ConcurrentHashMap<PostId, Ahead>()
    private val invalidations = AtomicLong()

    suspend fun resolve(postId: PostId, fetch: suspend () -> Post?): Post? {
        val scope = credentialScope(postId.source)
        return cached(postId, scope) ?: flights.share(FlightKey(postId, scope)) {
            val invalidation = invalidations.get()
            fetch()?.also { post ->
                val unchanged = invalidations.get() == invalidation && credentialScope(postId.source) == scope
                if (scope != null && unchanged && post.id == postId) remember(post, scope)
            }
        }
    }

    fun cached(postId: PostId): Post? = cached(postId, credentialScope(postId.source))

    fun forget(postId: PostId) {
        invalidations.incrementAndGet()
        ahead.remove(postId)
        synchronized(lock) { resolved.remove(postId) }
    }

    fun resolveAhead(postId: PostId, scope: CoroutineScope, fetch: suspend () -> Post?) {
        if (ahead.containsKey(postId)) return
        val request = scope.async(start = CoroutineStart.LAZY) {
            runCatchingPreservingCancellation { resolve(postId, fetch) }.getOrNull()
        }
        val pending = Ahead(credentialScope(postId.source), request)
        if (ahead.putIfAbsent(postId, pending) != null) return request.cancel()
        request.invokeOnCompletion { ahead.remove(postId, pending) }
        request.start()
    }

    suspend fun settled(postId: PostId, waitMs: Long): Post? {
        val scope = credentialScope(postId.source)
        cached(postId, scope)?.let { return it }
        val pending = ahead[postId]?.takeIf { it.scope == scope } ?: return null
        val post = withTimeoutOrNull(waitMs) { pending.request.await() } ?: return null
        return post.takeIf { it.id == postId && credentialScope(postId.source) == scope }
    }

    private fun cached(postId: PostId, scope: String?): Post? {
        if (scope == null) return null
        val entry = synchronized(lock) { resolved[postId] } ?: return null
        if (now() - entry.atMs <= RESOLVED_TTL_MS && entry.scope == scope) return entry.post
        synchronized(lock) { if (resolved[postId] === entry) resolved.remove(postId) }
        return null
    }

    private fun remember(post: Post, scope: String) {
        synchronized(lock) { resolved[post.id] = Resolved(post, scope, now()) }
    }
}

fun resolvedPostCredentialScope(
    credentialRevision: () -> Long,
    keepsOwnCredentials: (SourceKey) -> Boolean = { false },
    siteCookies: (SourceKey) -> String? = { null },
): (SourceKey) -> String? = { source ->
    if (keepsOwnCredentials(source)) {
        null
    } else {
        val identity = "${credentialRevision()}\u0000${siteCookies(source).orEmpty()}"
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()))
    }
}

internal const val RESOLVED_TTL_MS = 3 * 60_000L
private const val RESOLVED_CAPACITY = 128
private const val LOAD_FACTOR = 0.75f
private const val NANOS_PER_MILLI = 1_000_000L
