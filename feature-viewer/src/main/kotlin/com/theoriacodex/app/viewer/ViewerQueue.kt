package com.theoriacodex.app.viewer

import com.theoriacodex.app.viewer.state.ViewerQueueEntry
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

class ViewerQueue {
    private val nextId = AtomicLong(1L)
    private val mutableEntries = MutableStateFlow<List<ViewerQueueEntry>>(emptyList())
    val entries: StateFlow<List<ViewerQueueEntry>> = mutableEntries

    fun playNext(post: Post) {
        val entry = ViewerQueueEntry(nextId.getAndIncrement(), post)
        mutableEntries.update { current -> listOf(entry) + current.filterNot { it.post.id == post.id } }
    }

    fun add(post: Post) {
        val entry = ViewerQueueEntry(nextId.getAndIncrement(), post)
        mutableEntries.update { current -> current.filterNot { it.post.id == post.id } + entry }
    }

    fun remove(postId: PostId) = mutableEntries.update { current -> current.filterNot { it.post.id == postId } }

    fun consume(entryId: Long) = mutableEntries.update { current -> current.filterNot { it.id == entryId } }

    private var profileId: String? = null

    fun belongTo(profileId: String) {
        if (this.profileId != null && this.profileId != profileId) mutableEntries.value = emptyList()
        this.profileId = profileId
    }
}
