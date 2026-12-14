package com.theoriacodex.app.comments

import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.CommentTarget
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostComment
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.commentLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

interface PostCommentsActions {
    fun loadMore(post: Post)

    fun toggleReplies(post: Post, comment: PostComment)

    fun loadMoreReplies(post: Post, comment: PostComment)

    fun linkTo(post: Post, target: CommentTarget): String?

    fun focusShown(post: Post)

    companion object {
        val None = object : PostCommentsActions {
            override fun loadMore(post: Post) = Unit
            override fun toggleReplies(post: Post, comment: PostComment) = Unit
            override fun loadMoreReplies(post: Post, comment: PostComment) = Unit
            override fun linkTo(post: Post, target: CommentTarget): String? = null
            override fun focusShown(post: Post) = Unit
        }
    }
}

class PostCommentsController(
    private val loader: CommentsLoading,
    private val scope: CoroutineScope,
    private val beforeFirstFetch: suspend () -> Unit = {},
) : PostCommentsActions {
    private val lock = Any()
    private val jobs = mutableSetOf<Job>()
    private var generation = 0
    private val mutableState = MutableStateFlow<Map<PostId, PostCommentsState>>(emptyMap())
    val state: StateFlow<Map<PostId, PostCommentsState>> = mutableState.asStateFlow()

    fun show(post: Post) {
        if (post.id in mutableState.value || !loader.shouldFetchFirstPage(post)) return
        synchronized(lock) {
            if (post.id in mutableState.value) return
            mutableState.value += (post.id to PostCommentsState())
        }
        launch { beforeFirstFetch(); fetchTop(post) }
    }

    override fun loadMore(post: Post) {
        val token = synchronized(lock) {
            val top = mutableState.value[post.id]?.top ?: return
            if (top.status == CommentLoadStatus.Loading || top.nextPageToken == null && top.hasLoaded) return
            update(post.id) { it.copy(top = top.loading()) }
            top.nextPageToken
        }
        launch { fetchTop(post, token) }
    }

    override fun toggleReplies(post: Post, comment: PostComment) {
        val needsLoad = synchronized(lock) {
            val current = mutableState.value[post.id] ?: return
            val opening = comment.id !in current.expandedReplies
            update(post.id) {
                it.copy(expandedReplies = if (opening) it.expandedReplies + comment.id else it.expandedReplies - comment.id)
            }
            opening && current.replies[comment.id] == null
        }
        if (needsLoad) loadMoreReplies(post, comment)
    }

    override fun loadMoreReplies(post: Post, comment: PostComment) {
        val token = synchronized(lock) {
            val replies = mutableState.value[post.id]?.replies?.get(comment.id)
            if (replies?.status == CommentLoadStatus.Loading || replies != null && replies.hasLoaded && replies.nextPageToken == null) return
            update(post.id) { it.withReplies(comment.id) { list -> list.loading() } }
            replies?.nextPageToken
        }
        launch { fetch(post, token, comment) }
    }

    override fun linkTo(post: Post, target: CommentTarget): String? {
        val pageUrl = post.pageUrl?.takeIf(String::isNotBlank) ?: return null
        return commentLink(pageUrl, target, loader.nativeCommentAnchor(post.id.source, target.id))
    }

    override fun focusShown(post: Post) {
        synchronized(lock) { update(post.id) { it.copy(focusKey = null) } }
    }

    fun focus(post: Post, target: CommentTarget) {
        if (!loader.shouldFetchFirstPage(post)) return
        synchronized(lock) {
            if (post.id !in mutableState.value) mutableState.value += (post.id to PostCommentsState())
        }
        launch { beforeFirstFetch(); findFocus(post, target) }
    }

    private suspend fun findFocus(post: Post, target: CommentTarget) {
        val top = pageUntilFound(post, parent = null, id = target.parentId ?: target.id) ?: return
        if (target.parentId == null) {
            synchronized(lock) { update(post.id) { it.copy(focusKey = commentItemKey(top.id)) } }
            return
        }
        pageUntilFound(post, parent = top, id = target.id) ?: return
        synchronized(lock) {
            update(post.id) {
                it.copy(expandedReplies = it.expandedReplies + top.id, focusKey = replyItemKey(top.id, target.id))
            }
        }
    }

    private suspend fun pageUntilFound(post: Post, parent: PostComment?, id: String): PostComment? {
        var requests = 0
        while (true) {
            val list = mutableState.map { listFor(post.id, parent) }
                .first { it == null || !(it.hasLoaded && it.status == CommentLoadStatus.Loading) } ?: return null
            list.comments.firstOrNull { it.id == id }?.let { return it }
            if (requests == MAX_FOCUS_PAGES || list.hasLoaded && list.nextPageToken == null) return null
            synchronized(lock) {
                update(post.id) { state ->
                    if (parent == null) state.copy(top = state.top.loading()) else state.withReplies(parent.id, CommentList::loading)
                }
            }
            fetch(post, list.nextPageToken, parent)
            requests++
            if (listFor(post.id, parent)?.status == CommentLoadStatus.Failed) return null
        }
    }

    private fun listFor(id: PostId, parent: PostComment?): CommentList? =
        mutableState.value[id]?.let { state -> if (parent == null) state.top else state.replies[parent.id] ?: CommentList() }

    fun reset() {
        synchronized(lock) {
            generation++
            jobs.toList().forEach(Job::cancel)
            jobs.clear()
            mutableState.value = emptyMap()
        }
    }

    private fun launch(block: suspend () -> Unit) {
        val job = scope.launch { block() }
        synchronized(lock) { jobs += job }
        job.invokeOnCompletion { synchronized(lock) { jobs -= job } }
    }

    private suspend fun fetchTop(post: Post, token: String? = null) = fetch(post, token, parent = null)

    private suspend fun fetch(post: Post, token: String?, parent: PostComment?) {
        val requested = synchronized(lock) { generation }
        val result = runCatchingPreservingCancellation { loader.load(post, token, parent) }
        synchronized(lock) {
            if (generation != requested) return
            update(post.id) { state ->
                if (parent == null) {
                    state.copy(top = result.fold(state.top::withPage) { state.top.failed() })
                } else {
                    state.withReplies(parent.id) { list -> result.fold(list::withPage) { list.failed() } }
                }
            }
        }
    }

    private fun update(id: PostId, transform: (PostCommentsState) -> PostCommentsState) {
        mutableState.value = mutableState.value.let { map -> map[id]?.let { map + (id to transform(it)) } ?: map }
    }

    private companion object {
        const val MAX_FOCUS_PAGES = 10
    }
}
