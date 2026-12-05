package com.theoriacodex.app.codex

import androidx.compose.runtime.Composable
import com.theoriacodex.app.ui.components.FeedView
import com.theoriacodex.app.ui.components.SecondaryScreenAppBar
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.LibraryPost
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId

fun libraryPosts(rows: List<LibraryPost>, sort: CodexSortMode): List<Post> {
    val ties = compareBy<LibraryPost> { it.post.id.source }.thenBy { it.post.id.sourcePostId }
    val order = when (sort.storeOrder) {
        CodexSortMode.OLDEST_SAVED -> compareBy(LibraryPost::firstSavedAtEpochMs)
        CodexSortMode.BY_SOURCE -> compareBy<LibraryPost> { it.post.id.source }.thenByDescending(LibraryPost::lastSavedAtEpochMs)
        else -> compareByDescending(LibraryPost::lastSavedAtEpochMs)
    }
    return rows.sortedWith(order.then(ties)).map(LibraryPost::post)
}

fun refineLibraryPosts(stored: List<Post>, sort: CodexSortMode, durations: Map<PostId, Long>): List<Post> =
    if (sort == sort.storeOrder) stored else sortCodexPosts(stored, sort, emptyMap(), durations)

@Composable
fun LibrarySearchHeader(feed: FeedView, total: Int, onBack: () -> Unit) {
    val visible = feed.visiblePosts.size
    SecondaryScreenAppBar(title = "Library", subtitle = codexItemSummary(visible, total, filtersActive = visible != total), onBack = onBack)
}
