package com.theoriacodex.app.source

import com.theoriacodex.domain.coroutines.SharedFlights
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

class PostResolutionFlights(
    private val credentialScope: (SourceKey, pageUrl: String?) -> String? = { _, _ -> null },
    private val now: () -> Long = { System.nanoTime() / NANOS_PER_MILLI },
) {
    private class Resolved(val post: Post, val scope: String, val atMs: Long)

    private val flights = SharedFlights<PostId, Post?>()
    private val lock = Any()
    private val resolved = object : LinkedHashMap<PostId, Resolved>(RESOLVED_CAPACITY, LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<PostId, Resolved>) = size > RESOLVED_CAPACITY
    }
    private val ahead = ConcurrentHashMap<PostId, Deferred<Post?>>()

    suspend fun resolve(postId: PostId, fetch: suspend () -> Post?): Post? =
        cached(postId) ?: flights.share(postId) {
            val before = credentialScope(postId.source, null)
            fetch()?.also { post -> if (before != null && credentialScope(postId.source, null) == before) remember(postId, post) }
        }

    fun cached(postId: PostId): Post? {
        val entry = synchronized(lock) { resolved[postId] } ?: return null
        val fresh = now() - entry.atMs <= RESOLVED_TTL_MS && credentialScope(postId.source, entry.post.pageUrl) == entry.scope
        if (fresh) return entry.post
        synchronized(lock) { if (resolved[postId] === entry) resolved.remove(postId) }
        return null
    }

    fun forget(postId: PostId) {
        synchronized(lock) { resolved.remove(postId) }
    }

    fun resolveAhead(postId: PostId, scope: CoroutineScope, fetch: suspend () -> Post?) {
        if (ahead.containsKey(postId)) return
        val request = scope.async(start = CoroutineStart.LAZY) {
            runCatchingPreservingCancellation { resolve(postId, fetch) }.getOrNull()
        }
        if (ahead.putIfAbsent(postId, request) != null) return request.cancel()
        request.invokeOnCompletion { ahead.remove(postId, request) }
        request.start()
    }

    suspend fun settled(postId: PostId, waitMs: Long): Post? =
        cached(postId) ?: ahead[postId]?.let { request -> withTimeoutOrNull(waitMs) { request.await() } }

    private fun remember(postId: PostId, post: Post) {
        if (post.id != postId) return
        val scope = credentialScope(postId.source, post.pageUrl) ?: return
        synchronized(lock) { resolved[postId] = Resolved(post, scope, now()) }
    }
}

fun resolvedPostCredentialScope(
    credentialGeneration: () -> Long,
    keepsOwnCredentials: (SourceKey) -> Boolean = { false },
    siteCredentials: (url: String) -> String?,
): (SourceKey, String?) -> String? = { source, pageUrl ->
    if (keepsOwnCredentials(source)) {
        null
    } else {
        val identity = "${credentialGeneration()}\u0000${pageUrl?.let(siteCredentials).orEmpty()}"
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()))
    }
}

internal const val RESOLVED_TTL_MS = 3 * 60_000L
private const val RESOLVED_CAPACITY = 128
private const val LOAD_FACTOR = 0.75f
private const val NANOS_PER_MILLI = 1_000_000L
