package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.CodexItem
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId

data class LibraryPost(val post: Post, val firstSavedAtEpochMs: Long, val lastSavedAtEpochMs: Long)

data class LibrarySnapshot(val posts: List<LibraryPost>, val items: Map<PostId, List<CodexItem>>, val likes: Map<PostId, Long>) {
    val postsByCodex: Map<String, List<Post>> by lazy {
        val byCodex = HashMap<String, MutableList<Post>>()
        posts.forEach { saved -> items[saved.post.id].orEmpty().forEach { item -> byCodex.getOrPut(item.codexId, ::ArrayList) += saved.post } }
        byCodex
    }
    val lastSavedAtByCodex: Map<String, Long> by lazy {
        val latest = HashMap<String, Long>()
        items.values.forEach { held -> held.forEach { item -> latest.merge(item.codexId, item.savedAtEpochMs, ::maxOf) } }
        latest
    }

    fun codicesHolding(postId: PostId): Set<String> = items[postId].orEmpty().mapTo(linkedSetOf(), CodexItem::codexId)

    companion object {
        val Empty = LibrarySnapshot(emptyList(), emptyMap(), emptyMap())

        fun of(items: Collection<CodexItem>, likes: Map<PostId, Long>, posts: List<Post>): LibrarySnapshot {
            val itemsByPost = items.groupBy(CodexItem::postId)
            val library = posts.distinctBy(Post::id).mapNotNull { post ->
                val times = itemsByPost[post.id].orEmpty().map(CodexItem::savedAtEpochMs) + listOfNotNull(likes[post.id])
                if (times.isEmpty()) null else LibraryPost(post, times.min(), times.max())
            }
            val kept = library.mapTo(HashSet(library.size)) { it.post.id }
            return LibrarySnapshot(library, itemsByPost.filterKeys(kept::contains).mapValues { (_, held) -> held.sortedBy(CodexItem::codexId) }, likes)
        }
    }
}
