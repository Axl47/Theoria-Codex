package com.theoriacodex.app.codex

import androidx.compose.runtime.Composable
import com.theoriacodex.app.media.MediaDurationStates
import com.theoriacodex.app.media.knownMediaDurations
import com.theoriacodex.app.ui.components.FeedView
import com.theoriacodex.app.ui.components.SecondaryScreenAppBar
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.LibraryPost
import com.theoriacodex.domain.model.Post

fun libraryPosts(rows: List<LibraryPost>, sort: CodexSortMode, durations: MediaDurationStates? = null): List<Post> {
    val ties = compareBy<LibraryPost> { it.post.id.source }.thenBy { it.post.id.sourcePostId }
    val order = when (sort.storeOrder) {
        CodexSortMode.OLDEST_SAVED -> compareBy(LibraryPost::firstSavedAtEpochMs)
        CodexSortMode.BY_SOURCE -> compareBy<LibraryPost> { it.post.id.source }.thenByDescending(LibraryPost::lastSavedAtEpochMs)
        else -> compareByDescending(LibraryPost::lastSavedAtEpochMs)
    }
    val stored = rows.sortedWith(order.then(ties)).map(LibraryPost::post)
    if (sort == sort.storeOrder) return stored
    val known = durations?.takeIf { sort.usesDuration }?.let { knownMediaDurations(stored, it) }.orEmpty()
    return sortCodexPosts(stored, sort, emptyMap(), known)
}

@Composable
fun LibrarySearchHeader(feed: FeedView, total: Int, onBack: () -> Unit) {
    val visible = feed.visiblePosts.size
    SecondaryScreenAppBar(title = "Library", subtitle = codexItemSummary(visible, total, filtersActive = visible != total), onBack = onBack)
}
