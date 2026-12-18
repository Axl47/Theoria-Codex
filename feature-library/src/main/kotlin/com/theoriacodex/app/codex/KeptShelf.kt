package com.theoriacodex.app.codex

import com.theoriacodex.app.search.state.CachedFirstPage
import com.theoriacodex.domain.model.Post

internal class KeptShelf {
    var key: KeptShelfKey? = null
        private set
    var left = emptyList<Post>()
        private set
    private var allowed: (Post) -> Boolean = { true }
    private var posts = emptyList<Post>()
    private var phase = Phase.UNREAD

    val page: CachedFirstPage
        get() = when (phase) {
            Phase.SHOWN -> CachedFirstPage.SHOWN
            Phase.SCROLLED -> CachedFirstPage.SCROLLED
            else -> CachedFirstPage.NONE
        }
    val visible: List<Post> get() = if (page == CachedFirstPage.NONE) emptyList() else posts.filter(allowed)
    val shows: Boolean get() = visible.isNotEmpty()

    fun begin(key: KeptShelfKey?, allowed: (Post) -> Boolean, reads: Boolean): Boolean {
        if (key != this.key && page != CachedFirstPage.NONE) end()
        this.key = key
        this.allowed = allowed
        left = emptyList()
        if (phase != Phase.UNREAD || key == null || !reads) return false
        phase = Phase.READING
        return true
    }

    fun read(key: KeptShelfKey, posts: List<Post>, admitted: Boolean) {
        if (phase != Phase.READING) return
        if (key == this.key && admitted && posts.isNotEmpty()) {
            this.posts = posts
            phase = Phase.SHOWN
        } else end()
    }

    fun scrolled(): Boolean {
        if (!shows || phase != Phase.SHOWN) return false
        phase = Phase.SCROLLED
        return true
    }

    fun leave(shown: List<Post>) {
        left = shown
        end()
    }

    fun forgetLeft() {
        left = emptyList()
    }

    fun allows(post: Post) = allowed(post)

    fun end() {
        posts = emptyList()
        phase = Phase.OVER
    }

    private enum class Phase { UNREAD, READING, SHOWN, SCROLLED, OVER }
}
