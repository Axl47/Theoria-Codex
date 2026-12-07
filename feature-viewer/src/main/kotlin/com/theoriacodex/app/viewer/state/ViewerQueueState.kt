package com.theoriacodex.app.viewer.state

import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId

data class ViewerQueueEntry(val id: Long, val post: Post)

data class ViewerPlayedEntry(val postId: PostId, val follows: PostId, val anchor: PostId?)

data class ViewerQueueState(
    val entries: List<ViewerQueueEntry> = emptyList(),
    val played: List<ViewerPlayedEntry> = emptyList(),
    val extraPostIds: Set<PostId> = emptySet(),
)

internal val ViewerUiState.queueOwner: Boolean
    get() = ViewerBlocker.HIDDEN !in blockers && series == null

internal val ViewerUiState.pendingQueue: List<ViewerQueueEntry>
    get() = if (queueOwner) queue.entries else emptyList()

internal fun ViewerUiState.consumingCurrent(previous: ViewerUiState): ViewerUiState {
    val current = currentPage?.post?.id ?: return this
    val entry = pendingQueue.firstOrNull { it.post.id == current } ?: return this
    return queueConsumed(entry, previous.currentPage?.post?.id?.takeIf { it != current })
}

internal fun ViewerUiState.queueChanged(entries: List<ViewerQueueEntry>, added: List<ViewerPageState>): ViewerUiState {
    val current = currentPage?.post?.id
    val pending = entries.mapTo(mutableSetOf()) { it.post.id }
    return copy(
        pages = pages + added,
        queue = queue.copy(
            entries = entries,
            played = queue.played.filterNot { it.postId in pending && it.postId != current },
            extraPostIds = queue.extraPostIds + added.map { it.post.id },
        ),
    )
}

private fun ViewerUiState.queueConsumed(entry: ViewerQueueEntry, follows: PostId?): ViewerUiState {
    val placed = follows?.let { ViewerPlayedEntry(entry.post.id, it, streamAnchor(it)) }
    return copy(
        queue = queue.copy(
            entries = queue.entries - entry,
            played = if (placed == null) queue.played else queue.played.filterNot { it.postId == entry.post.id } + placed,
        ),
    )
}

internal fun ViewerUiState.queueAnchor(postId: PostId): PostId? = queue.played.lastOrNull { it.postId == postId }?.anchor

private fun ViewerUiState.streamAnchor(postId: PostId): PostId? = when {
    queue.played.any { it.postId == postId } -> queueAnchor(postId)
    postId in queue.extraPostIds -> null
    postId in related.extraPostIds -> related.navigation?.anchor
    else -> postId
}

internal fun List<PostId>.withQueue(state: ViewerUiState, currentId: PostId?): List<PostId> {
    val pending = state.pendingQueue.map { it.post.id }
    val played = state.queue.played.filterNot { it.postId in pending }
    val moved = pending.toSet() + played.map { it.postId }
    if (moved.isEmpty()) return this
    val queued = if (currentId == null) emptyList() else listOf(currentId) + pending.filterNot { it == currentId }
    val upNext = queued.zipWithNext { follows, postId -> ViewerPlayedEntry(postId, follows, anchor = null) }
    val slots = map { ViewerSlot(it, held = it in moved) }.toMutableList()
    slots.place((played + upNext).toMutableList(), currentId)
    return slots.filterNot { it.held }.map { it.id }.distinct()
}

private class ViewerSlot(val id: PostId, val held: Boolean)

private fun MutableList<ViewerSlot>.place(entries: MutableList<ViewerPlayedEntry>, currentId: PostId?) {
    while (true) {
        if (placeEach(entries)) continue
        if (placeFirst(entries)) continue
        if (currentId == null || slotOf(currentId, held = false) >= 0) return
        add(ViewerSlot(currentId, held = false))
    }
}

private fun MutableList<ViewerSlot>.placeEach(entries: MutableList<ViewerPlayedEntry>): Boolean {
    val placed = entries.filter { entry -> placeAfter(entry, held = false) }
    entries -= placed.toSet()
    return placed.isNotEmpty()
}

private fun MutableList<ViewerSlot>.placeFirst(entries: MutableList<ViewerPlayedEntry>): Boolean {
    val entry = entries.firstOrNull { entry -> placeAfter(entry, held = true) } ?: return false
    entries -= entry
    return true
}

private fun MutableList<ViewerSlot>.placeAfter(entry: ViewerPlayedEntry, held: Boolean): Boolean {
    val at = slotOf(entry.follows, held).takeIf { it >= 0 } ?: entry.anchor?.let { slotOf(it, held) }?.takeIf { it >= 0 } ?: return false
    add(at + 1, ViewerSlot(entry.postId, held = false))
    return true
}

private fun List<ViewerSlot>.slotOf(id: PostId, held: Boolean) = indexOfFirst { it.id == id && it.held == held }
