package com.theoriacodex.app.codex

import androidx.compose.runtime.Composable
import com.theoriacodex.app.ui.components.FeedView
import com.theoriacodex.app.ui.components.SecondaryScreenAppBar
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.LibraryPost
import com.theoriacodex.domain.model.Post

fun libraryPosts(rows: List<LibraryPost>, sort: CodexSortMode): List<Post> {
    val ties = compareBy<LibraryPost> { it.post.id.source }.thenBy { it.post.id.sourcePostId }
    val order = when (sort.storeOrder) {
        CodexSortMode.OLDEST_SAVED -> compareBy(LibraryPost::firstSavedAtEpochMs)
        CodexSortMode.BY_SOURCE -> compareBy<LibraryPost> { it.post.id.source }.thenByDescending(LibraryPost::lastSavedAtEpochMs)
        else -> compareByDescending(LibraryPost::lastSavedAtEpochMs)
    }
    return rows.sortedWith(order.then(ties)).map(LibraryPost::post)
}

@Composable
fun LibraryHeader(feed: FeedView, onBack: () -> Unit) {
    SecondaryScreenAppBar(title = "Library", subtitle = "${feed.visiblePosts.size} posts", onBack = onBack)
}
