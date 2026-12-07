package com.theoriacodex.app.viewer.state

import com.theoriacodex.app.viewer.viewerPostNavigation
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId

data class ViewerQueueEntry(val id: Long, val post: Post)

data class ViewerQueueState(
    val entries: List<ViewerQueueEntry> = emptyList(),
    val shown: List<PostId> = emptyList(),
    val extraPostIds: Set<PostId> = emptySet(),
)

internal val ViewerUiState.queueOwner: Boolean
    get() = ViewerBlocker.HIDDEN !in blockers && series == null

internal val ViewerUiState.pendingQueue: List<ViewerQueueEntry>
    get() = if (queueOwner) queue.entries else emptyList()

internal fun ViewerUiState.consumingCurrent(previous: ViewerUiState): ViewerUiState {
    val current = currentPage?.post?.id ?: return this
    val entry = pendingQueue.firstOrNull { it.post.id == current } ?: return this
    val waiting = pendingQueue.mapTo(mutableSetOf()) { it.post.id } - current
    val shown = viewerPostNavigation(previous).pages.map { it.post.id }.filterNot { it in waiting }
    return copy(queue = queue.copy(entries = queue.entries - entry, shown = if (current in shown) shown else shown + current))
}

internal fun ViewerUiState.queueChanged(entries: List<ViewerQueueEntry>, added: List<ViewerPageState>): ViewerUiState = copy(
    pages = pages + added,
    queue = queue.copy(entries = entries, extraPostIds = queue.extraPostIds + added.map { it.post.id }),
)

internal fun ViewerUiState.queueAnchor(postId: PostId): PostId? {
    val at = queue.shown.indexOf(postId).takeIf { it >= 0 } ?: return null
    return queue.shown.take(at).lastOrNull { it !in queue.extraPostIds && it !in related.extraPostIds }
}

internal fun List<PostId>.withQueue(state: ViewerUiState, currentId: PostId?): List<PostId> {
    val pending = state.pendingQueue.map { it.post.id }.filterNot { it == currentId }
    if (pending.isEmpty() && state.queue.shown.isEmpty()) return this
    val present = toSet() + state.queue.extraPostIds
    val order = state.queue.shown.filter { it in present && it !in pending }.distinct().toMutableList()
    val placed = order.toMutableSet()
    var furthest = -1
    for (id in this) {
        if (id in pending) continue
        if (id in placed) {
            furthest = maxOf(furthest, order.indexOf(id))
        } else {
            order.add(++furthest, id)
            placed += id
        }
    }
    if (currentId != null && currentId !in placed) order += currentId
    if (currentId != null) order.addAll(order.indexOf(currentId) + 1, pending)
    return order
}
