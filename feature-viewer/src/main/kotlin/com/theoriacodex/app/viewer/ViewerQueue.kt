package com.theoriacodex.app.viewer

import com.theoriacodex.app.viewer.state.ViewerQueueEntry
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update

class ViewerQueue {
    private val nextId = AtomicLong(1L)
    private val mutableEntries = MutableStateFlow<List<ViewerQueueEntry>>(emptyList())
    private var profileId: String? = null
    val entries: StateFlow<List<ViewerQueueEntry>> = mutableEntries

    fun playNext(post: Post) {
        val entry = ViewerQueueEntry(nextId.getAndIncrement(), post)
        mutableEntries.update { current -> listOf(entry) + current.filterNot { it.post.id == post.id } }
    }

    fun add(post: Post) {
        val entry = ViewerQueueEntry(nextId.getAndIncrement(), post)
        mutableEntries.update { current -> current.filterNot { it.post.id == post.id } + entry }
    }

    fun remove(postId: PostId): (() -> Unit)? {
        val profile = profileId
        val before = mutableEntries.getAndUpdate { current -> current.filterNot { it.post.id == postId } }
        val index = before.indexOfFirst { it.post.id == postId }
        if (index < 0) return null
        val removed = before[index].post
        val followers = before.drop(index + 1).mapTo(mutableSetOf()) { it.id }
        return {
            val restored = ViewerQueueEntry(nextId.getAndIncrement(), removed)
            mutableEntries.update { current ->
                if (profile != profileId || current.any { it.post.id == postId }) return@update current
                val at = current.indexOfFirst { it.id in followers }.takeIf { it >= 0 } ?: current.size
                current.toMutableList().apply { add(at, restored) }
            }
        }
    }

    fun consume(entryId: Long) = mutableEntries.update { current -> current.filterNot { it.id == entryId } }

    fun belongTo(profileId: String) {
        if (this.profileId != null && this.profileId != profileId) mutableEntries.value = emptyList()
        this.profileId = profileId
    }
}
