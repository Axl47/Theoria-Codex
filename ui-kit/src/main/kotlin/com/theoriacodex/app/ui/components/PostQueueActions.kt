package com.theoriacodex.app.ui.components

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId

@Immutable
class PostQueueActions(
    val posts: State<List<Post>> = mutableStateOf(emptyList()),
    val playNext: (Post) -> Unit,
    val add: (Post) -> Unit,
    val remove: (PostId) -> (() -> Unit)?,
    val announce: (String) -> Unit = {},
) {
    fun removeAndAnnounce(postId: PostId) {
        if (remove(postId) != null) announce("Removed from queue")
    }

    fun positionOf(postId: PostId): Int? = posts.value.indexOfFirst { it.id == postId }.takeIf { it >= 0 }?.plus(1)
}
