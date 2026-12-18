package com.theoriacodex.app.post

import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal const val LIKE_TARGET_TIMEOUT_MS = 5_000L

internal class LikeTargets(private val scope: CoroutineScope) {
    private class Request(val id: Long, val liked: Boolean, val written: Boolean = false)

    private val lock = Any()
    private var requests = emptyMap<String, Map<PostId, Request>>()
    private var stored = emptyMap<String, Set<PostId>>()
    private var nextId = 0L
    private val published = MutableStateFlow<Map<String, Map<PostId, Boolean>>>(emptyMap())
    val state: StateFlow<Map<String, Map<PostId, Boolean>>> = published.asStateFlow()

    fun request(profileId: String, postId: PostId): Long = synchronized(lock) {
        val shown = requests[profileId]?.get(postId)?.liked ?: (postId in stored[profileId].orEmpty())
        val id = ++nextId
        put(profileId, postId, Request(id, liked = !shown))
        id
    }

    fun committed(profileId: String, postId: PostId, id: Long, liked: Boolean) {
        val kept = synchronized(lock) {
            if (requests[profileId]?.get(postId)?.id != id) return
            val agrees = (postId in stored[profileId].orEmpty()) == liked
            if (agrees) remove(profileId, postId) else put(profileId, postId, Request(id, liked, written = true))
            !agrees
        }
        if (kept) scope.launch {
            delay(LIKE_TARGET_TIMEOUT_MS)
            synchronized(lock) { if (requests[profileId]?.get(postId)?.id == id) remove(profileId, postId) }
        }
    }

    fun failed(profileId: String, postId: PostId, id: Long) = synchronized(lock) {
        if (requests[profileId]?.get(postId)?.id == id) remove(profileId, postId)
    }

    fun settle(profileId: String, liked: Set<PostId>) = synchronized(lock) {
        stored = stored + (profileId to liked)
        val current = requests[profileId] ?: return@synchronized
        val left = current.filterNot { (postId, request) -> request.written && (postId in liked) == request.liked }
        if (left.size != current.size) {
            requests = if (left.isEmpty()) requests - profileId else requests + (profileId to left)
            publish()
        }
    }

    private fun put(profileId: String, postId: PostId, request: Request) {
        requests = requests + (profileId to requests[profileId].orEmpty() + (postId to request))
        publish()
    }

    private fun remove(profileId: String, postId: PostId) {
        val left = requests[profileId].orEmpty() - postId
        requests = if (left.isEmpty()) requests - profileId else requests + (profileId to left)
        publish()
    }

    private fun publish() {
        published.value = requests.mapValues { (_, posts) -> posts.mapValues { (_, request) -> request.liked } }
    }
}

internal fun Set<PostId>.withLikeTargets(targets: Map<PostId, Boolean>): Set<PostId> =
    if (targets.isEmpty()) this else toMutableSet().apply { targets.forEach { (postId, liked) -> if (liked) add(postId) else remove(postId) } }
