package com.theoriacodex.app.codex

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull

@Stable
class SaveSuggestionsByPost {
    private val loaded = mutableStateMapOf<PostId, SaveSuggestions>()

    operator fun get(post: PostId): SaveSuggestions? = loaded[post]

    fun updates(post: PostId): Flow<SaveSuggestions> = snapshotFlow { loaded[post] }.filterNotNull()

    fun put(post: PostId, suggestions: SaveSuggestions) {
        loaded[post] = suggestions
    }

    fun forget(post: PostId) {
        loaded.remove(post)
    }
}

@Composable
fun ObserveSaveSuggestions(into: SaveSuggestionsByPost, posts: List<Post>, query: Query?, limit: Int, active: Boolean = true) {
    val quickSave = LocalQuickSave.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    posts.forEach { post ->
        key(into, post.id) {
            DisposableEffect(Unit) { onDispose { into.forget(post.id) } }
            LaunchedEffect(quickSave, lifecycle, query, limit, post.canonicalTags, post.rawTags, active) {
                if (!active) return@LaunchedEffect
                lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    quickSave.suggestions(post, query, limit).collect { into.put(post.id, it) }
                }
            }
        }
    }
}
