package com.theoriacodex.app.viewer

import com.theoriacodex.app.viewer.state.ViewerPageState
import com.theoriacodex.app.viewer.state.ViewerRelatedNavigation
import com.theoriacodex.app.viewer.state.ViewerUiState
import com.theoriacodex.app.viewer.state.inShownOrder
import com.theoriacodex.app.viewer.state.queueAnchor
import com.theoriacodex.app.viewer.state.withQueue
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId

data class ViewerPostNavigation(
    val originalPosts: List<Post>,
    val pages: List<ViewerPageState>,
    val sourceIndices: List<Int>,
    val currentIndex: Int,
    val stripAnchorIndex: Int,
    val stripPostId: PostId?,
    val branchAnchor: PostId?,
    val history: List<PostId>,
) {
    fun stripPosts(state: ViewerUiState, displayed: List<Post>): List<Post> {
        if (branchAnchor == null) return displayed
        if (state.queue.shown.isEmpty() && state.queue.entries.isEmpty()) return originalPosts
        val anchor = stripPostId ?: branchAnchor
        val byId = state.pages.associate { it.post.id to it.post }
        return originalPosts.map { it.id }.inShownOrder(state, anchor).withQueue(state, anchor).mapNotNull(byId::get)
    }

    val neighbours: List<ViewerPageState>
        get() = listOfNotNull(pages.getOrNull(currentIndex + 1), pages.getOrNull(currentIndex - 1))
}

fun viewerPostNavigation(state: ViewerUiState, pendingPostId: PostId? = null): ViewerPostNavigation {
    val indicesById = state.pages.mapIndexed { index, page -> page.post.id to index }.toMap()
    val originalPosts = state.stream.mapNotNull { id -> indicesById[id]?.let { state.pages[it].post } }
    val currentId = state.currentPage?.post?.id
    val branch = state.related.navigation?.takeIf { currentId in it.postIds || pendingPostId in it.postIds }
    val originalIds = originalPosts.map { it.id }
    val history = (branch?.let { branchDisplayOrder(originalIds.inShownOrder(state, null) - state.queue.extraPostIds, it, pendingPostId) } ?: originalIds)
        .inShownOrder(state, currentId)
    val ids = history.withQueue(state, currentId)
    val indices = ids.mapNotNull(indicesById::get)
    val pages = indices.map(state.pages::get)
    val currentIndex = pages.indexOfFirst { it.post.id == currentId }.coerceAtLeast(0)
    val anchor = state.streamAnchor()
    return ViewerPostNavigation(
        originalPosts = originalPosts, pages = pages, sourceIndices = indices,
        currentIndex = currentIndex,
        stripAnchorIndex = originalPosts.indexOfFirst { it.id == anchor }.coerceAtLeast(0),
        stripPostId = pages.subList(0, minOf(currentIndex + 1, pages.size)).lastOrNull { it.post.id !in state.related.extraPostIds }?.post?.id,
        branchAnchor = branch?.anchor,
        history = history,
    )
}

fun ViewerUiState.streamAnchor(): PostId? {
    val currentId = currentPage?.post?.id
    return currentId?.takeIf { it in stream }
        ?: currentId?.takeIf { it in queue.extraPostIds }?.let(::queueAnchor)
        ?: related.navigation?.anchor
}

private fun branchDisplayOrder(originals: List<PostId>, branch: ViewerRelatedNavigation, pendingPostId: PostId?): List<PostId> {
    val anchorIndex = originals.indexOf(branch.anchor)
    return buildList {
        add(branch.anchor)
        addAll(branch.postIds)
        originals.getOrNull(anchorIndex + 1)?.let(::add)
        pendingPostId?.let(::add)
    }.distinct()
}

internal fun ViewerUiState.forOriginalNavigation(): ViewerUiState {
    val indicesById = pages.mapIndexed { index, page -> page.post.id to index }.toMap()
    val originalPages = stream.mapNotNull { id -> indicesById[id]?.let(pages::get) }
    if (originalPages == pages) return this
    val selected = streamAnchor()
    return copy(pages = originalPages, currentPageIndex = originalPages.indexOfFirst { it.post.id == selected }.coerceAtLeast(0))
}
