package com.theoriacodex.app.triage

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.theoriacodex.app.codex.LocalQuickSave
import com.theoriacodex.app.codex.ObserveSaveSuggestions
import com.theoriacodex.app.codex.SAVE_MENU_CODICES
import com.theoriacodex.app.codex.SaveSuggestions
import com.theoriacodex.app.codex.SaveSuggestionsByPost
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

@Composable
internal fun rememberTriageSuggestions(posts: List<Post>, query: Query?): SaveSuggestionsByPost {
    val quickSave = LocalQuickSave.current
    val suggestions = remember(quickSave, query) { SaveSuggestionsByPost() }
    ObserveSaveSuggestions(suggestions, posts, query, SAVE_MENU_CODICES)
    return suggestions
}

internal suspend fun SaveSuggestionsByPost.await(post: PostId): SaveSuggestions? =
    withTimeoutOrNull(SUGGESTIONS_WAIT_MS) { updates(post).first() }

private const val SUGGESTIONS_WAIT_MS = 3_000L
