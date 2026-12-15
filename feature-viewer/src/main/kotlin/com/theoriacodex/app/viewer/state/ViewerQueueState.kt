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
    val origin = previous.takeIf { it.session == session } ?: this
    val history = origin.shownHistory().toMutableList()
    val after = origin.currentPage?.post?.id?.takeIf { it != current && it in history }
    if (after != null) {
        history -= current
        history.add(history.indexOf(after) + 1, current)
    } else if (current !in history) {
        history += current
    }
    return copy(queue = queue.copy(entries = queue.entries - entry, shown = history))
}

private fun ViewerUiState.shownHistory(): List<PostId> {
    val navigation = viewerPostNavigation(this)
    val anchor = navigation.branchAnchor ?: return navigation.history
    val feed = stream.inShownOrder(this, null)
    val feedIds = feed.toSet()
    val openedOn = related.navigation?.postIds?.firstOrNull()?.takeIf { it in feedIds && queueAnchor(it) == anchor } ?: anchor
    return feed.toMutableList().apply { addAll(indexOf(openedOn) + 1, navigation.history.filterNot { it in feedIds }) }
}

internal fun ViewerUiState.queueChanged(entries: List<ViewerQueueEntry>, added: List<ViewerPageState>): ViewerUiState = copy(
    pages = pages + added,
    queue = queue.copy(entries = entries, extraPostIds = queue.extraPostIds + added.map { it.post.id }),
)

internal fun ViewerUiState.queueAnchor(postId: PostId): PostId? {
    val at = queue.shown.indexOf(postId).takeIf { it >= 0 } ?: return null
    return queue.shown.take(at).lastOrNull { it !in queue.extraPostIds && it !in related.extraPostIds }
}

internal fun List<PostId>.inShownOrder(state: ViewerUiState, currentId: PostId?): List<PostId> {
    if (state.queue.shown.isEmpty()) return if (currentId == null || currentId in this) this else this + currentId
    val present = toSet() + state.queue.extraPostIds
    val shown = state.queue.shown.filter { it in present }.distinct()
    val slots = shown.withIndex().associate { (index, id) -> id to index }
    val unseen = mutableMapOf<Int, MutableList<PostId>>()
    val inserted = mutableSetOf<PostId>()
    var furthest = -1
    for (id in this) {
        val slot = slots[id]
        if (slot != null) {
            furthest = maxOf(furthest, slot)
        } else if (inserted.add(id)) {
            unseen.getOrPut(furthest) { mutableListOf() } += id
        }
    }
    val order = ArrayList<PostId>(shown.size + inserted.size + 1)
    unseen[-1]?.let(order::addAll)
    shown.forEachIndexed { index, id ->
        order += id
        unseen[index]?.let(order::addAll)
    }
    if (currentId != null && currentId !in slots && currentId !in inserted) order += currentId
    return order
}

internal fun List<PostId>.withQueue(state: ViewerUiState, currentId: PostId?): List<PostId> {
    val pending = state.pendingQueue.map { it.post.id }.filterNot { it == currentId }
    if (pending.isEmpty() || currentId == null) return this
    val order = filterNot { it in pending }.toMutableList()
    order.addAll(order.indexOf(currentId) + 1, pending)
    return order
}
