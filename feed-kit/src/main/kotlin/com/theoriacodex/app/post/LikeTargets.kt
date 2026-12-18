package com.theoriacodex.app.post

import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

const val LIKE_TARGET_TIMEOUT_MS = 5_000L

class LikeTargets(private val scope: CoroutineScope, private val timeoutMs: Long = LIKE_TARGET_TIMEOUT_MS) {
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

    fun finish(profileId: String, postId: PostId, id: Long, written: Boolean) {
        val kept = synchronized(lock) {
            val current = requests[profileId]?.get(postId)?.takeIf { it.id == id } ?: return
            val agrees = (postId in stored[profileId].orEmpty()) == current.liked
            if (!written || agrees) remove(profileId, postId) else put(profileId, postId, Request(id, current.liked, written = true))
            written && !agrees
        }
        if (kept) scope.launch {
            delay(timeoutMs)
            synchronized(lock) { if (requests[profileId]?.get(postId)?.id == id) remove(profileId, postId) }
        }
    }

    fun settle(profileId: String, liked: Set<PostId>) = synchronized(lock) {
        stored = stored + (profileId to liked)
        requests[profileId].orEmpty().filter { (postId, request) -> request.written && (postId in liked) == request.liked }
            .keys.forEach { remove(profileId, it) }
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

fun Set<PostId>.withLikeTargets(targets: Map<PostId, Boolean>): Set<PostId> =
    if (targets.isEmpty()) this else this - targets.filterValues { !it }.keys + targets.filterValues { it }.keys
