package com.theoriacodex.app.viewer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.theoriacodex.app.codex.ObserveSaveSuggestions
import com.theoriacodex.app.codex.SAVE_MENU_CODICES
import com.theoriacodex.app.codex.SaveSuggestionsByPost
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

@Stable
internal class ViewerSaveRankings {
    val live = SaveSuggestionsByPost()
    private var lastCurrent by mutableStateOf<ViewerPostSuggestions?>(null)

    fun of(postId: PostId): ViewerPostSuggestions? =
        live[postId]?.let { ViewerPostSuggestions(postId, it) } ?: lastCurrent?.takeIf { it.postId != postId }

    suspend fun keepAsFallback(postId: PostId) {
        live.updates(postId).collect { lastCurrent = ViewerPostSuggestions(postId, it) }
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
        rankings.live.updates(wantedIds.first()).first()
        admitted = wantedIds.toSet()
    }
    LaunchedEffect(rankings, current.id) { rankings.keepAsFallback(current.id) }
    ObserveSaveSuggestions(rankings.live, wanted.filter { it.id in admitted }, context.query, SAVE_MENU_CODICES + 1, active)
}

private const val SUGGESTION_SETTLE_MS = 250L
