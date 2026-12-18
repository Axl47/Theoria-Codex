package com.theoriacodex.app.codex

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import com.theoriacodex.app.ui.components.RetainedFrames
import com.theoriacodex.app.ui.components.rememberComputedOffMain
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

private val LibraryStoreFrames = RetainedFrames<LibraryPost, List<Post>>()

@Composable
fun rememberLibraryPosts(profileId: String, rows: List<LibraryPost>?, sort: CodexSortMode): List<Post>? = rows?.let { loaded ->
    key(profileId) {
        val storeSort = sort.storeOrder
        rememberComputedOffMain(loaded, storeSort, retainKey = LibraryStoreFrames.at("library-store:$profileId")) { libraryPosts(loaded, storeSort) }
    }
}

@Composable
fun LibrarySearchHeader(feed: FeedView, total: Int?, ready: Boolean, notSearched: Int, onBack: () -> Unit) {
    val subtitle = total?.let { librarySearchSubtitle(if (feed.countPending) it else feed.visiblePosts.size, it, ready, notSearched) }
    SecondaryScreenAppBar(title = "Library", subtitle = subtitle, onBack = onBack)
}

internal fun librarySearchSubtitle(visible: Int, total: Int, ready: Boolean, notSearched: Int): String {
    if (!ready) return codexItemSummary(total, total, filtersActive = false)
    val summary = codexItemSummary(visible, total, filtersActive = visible != total)
    return if (notSearched > 0) "$summary · $notSearched not searched yet" else summary
}
