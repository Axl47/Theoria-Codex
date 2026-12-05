package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.CodexItem
import com.theoriacodex.domain.model.Post

data class LibraryPost(val post: Post, val firstSavedAtEpochMs: Long, val lastSavedAtEpochMs: Long)

fun libraryPostsOf(items: List<CodexItem>, posts: List<Post>): List<LibraryPost> {
    val saves = items.groupBy(CodexItem::postId)
    return posts.distinctBy(Post::id).mapNotNull { post ->
        saves[post.id]?.let { held -> LibraryPost(post, held.minOf(CodexItem::savedAtEpochMs), held.maxOf(CodexItem::savedAtEpochMs)) }
    }
}
