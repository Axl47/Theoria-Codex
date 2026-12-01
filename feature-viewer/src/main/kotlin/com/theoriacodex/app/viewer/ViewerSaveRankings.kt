package com.theoriacodex.app.viewer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.theoriacodex.app.codex.LocalQuickSave
import com.theoriacodex.app.codex.SAVE_MENU_CODICES
import com.theoriacodex.app.codex.SaveSuggestions
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

@Stable
internal class ViewerSaveRankings {
    private val live = mutableStateMapOf<PostId, SaveSuggestions>()
    private var lastCurrent by mutableStateOf<ViewerPostSuggestions?>(null)

    fun of(postId: PostId): ViewerPostSuggestions? =
        live[postId]?.let { ViewerPostSuggestions(postId, it) } ?: lastCurrent?.takeIf { it.postId != postId }

    fun put(postId: PostId, suggestions: SaveSuggestions) {
        live[postId] = suggestions
    }

    fun drop(postId: PostId) {
        live.remove(postId)
    }

    suspend fun awaitRanked(postId: PostId) {
        snapshotFlow { postId in live }.first { it }
    }

    suspend fun keepAsFallback(postId: PostId) {
        snapshotFlow { live[postId] }.filterNotNull().collect { lastCurrent = ViewerPostSuggestions(postId, it) }
    }
}

@Composable
internal fun ViewerSaveRanking(context: ViewerSaveContext, current: Post, neighbours: List<Post>, active: Boolean) {
    val rankings = context.rankings
    val wanted = (listOf(current) + neighbours).distinctBy(Post::id)
    val wantedIds = wanted.map(Post::id)
    var admitted by remember(rankings) { mutableStateOf(emptySet<PostId>()) }
    LaunchedEffect(rankings, wantedIds, active) {
        admitted = admitted.filterTo(mutableSetOf()) { it in wantedIds }
        if (!active) return@LaunchedEffect
        delay(SUGGESTION_SETTLE_MS)
        admitted = admitted + wantedIds.first()
        rankings.awaitRanked(wantedIds.first())
        admitted = wantedIds.toSet()
    }
    LaunchedEffect(rankings, current.id) { rankings.keepAsFallback(current.id) }
    wanted.filter { it.id in admitted }.forEach { post ->
        key(rankings, post.id) { ViewerPostRanking(rankings, context.query, post, active) }
    }
}

@Composable
private fun ViewerPostRanking(rankings: ViewerSaveRankings, query: Query?, post: Post, active: Boolean) {
    val quickSave = LocalQuickSave.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(quickSave, lifecycle, post.canonicalTags, post.rawTags, active) {
        if (!active) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            quickSave.suggestions(post, query, SAVE_MENU_CODICES + 1).collect { rankings.put(post.id, it) }
        }
    }
    DisposableEffect(Unit) { onDispose { rankings.drop(post.id) } }
}

private const val SUGGESTION_SETTLE_MS = 250L
