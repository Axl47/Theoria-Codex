package com.theoriacodex.app.ui.components

import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridLayoutInfo
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import com.theoriacodex.app.ui.LocalTabShown
import com.theoriacodex.domain.model.PostId
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.withContext

@Composable
fun SeenPostsEffect(
    grid: LazyStaggeredGridState,
    tracked: Set<PostId>,
    onSeen: SeenPostsReport,
    copies: Map<PostId, Set<PostId>> = emptyMap(),
    covered: () -> Boolean = { false },
) {
    val tabShown = LocalTabShown.current
    val hidden by rememberUpdatedState(covered)
    val byKey = remember(tracked) { tracked.associateBy(::feedPostItemKey) }
    val targets by rememberUpdatedState(byKey)
    val report by rememberUpdatedState(onSeen)
    val standsFor by rememberUpdatedState(copies)
    val seen = onSeen.seen
    LaunchedEffect(grid, seen) {
        val reported = mutableMapOf<PostId, Set<PostId>>()
        val pending = mutableSetOf<PostId>()
        suspend fun flush() {
            if (pending.isEmpty()) return
            val batch = pending.toSet()
            pending.clear()
            batch.filter { feedPostItemKey(it) in targets }.forEach { reported[it] = standsFor[it].orEmpty() }
            withContext(NonCancellable) { report.write(batch) }
        }
        try {
            snapshotFlow {
                val current = targets
                val record = standsFor
                if (!tabShown() || hidden()) SeenFrame(false, null, current, record)
                else SeenFrame(grid.isScrollInProgress, grid.layoutInfo.mostlyVisibleKeys(), current, record)
            }
                .collect { (scrolling, visible, tracking, record) ->
                    reported.entries.removeAll { (id, had) -> feedPostItemKey(id) !in tracking || record[id].orEmpty() != had }
                    if (visible != null) {
                        seen.items.addAll(visible)
                        pending += tracking.filterKeys(seen.items::contains).values.filterNot(reported::containsKey)
                    }
                    if (!scrolling) flush()
                }
        } finally {
            flush()
        }
    }
}

private data class SeenFrame(
    val scrolling: Boolean,
    val visible: Set<Any>?,
    val tracking: Map<String, PostId>,
    val copies: Map<PostId, Set<PostId>>,
)

class SeenPosts {
    internal val items: MutableSet<Any> = ConcurrentHashMap.newKeySet()
    private val openedByFeed = MutableStateFlow<Map<String, Set<PostId>>>(emptyMap())
    val opened = openedByFeed.asStateFlow()

    fun show(posts: Iterable<PostId>) {
        posts.mapTo(items, ::feedPostItemKey)
    }

    fun open(post: PostId, feedKey: String): Set<PostId> {
        show(listOf(post))
        return openedByFeed.updateAndGet { feeds -> feeds + (feedKey to feeds[feedKey].orEmpty() + post) }.getValue(feedKey)
    }
}

class SeenPostsReport(val seen: SeenPosts, val write: suspend (Set<PostId>) -> Unit)

internal fun LazyStaggeredGridLayoutInfo.mostlyVisibleKeys(): Set<Any> = visibleItemsInfo.filter { item ->
    val visible = minOf(item.offset.y + item.size.height, viewportEndOffset) - maxOf(item.offset.y, viewportStartOffset)
    val target = minOf(item.size.height, viewportEndOffset - viewportStartOffset)
    visible > 0 && visible * 2 >= target
}.mapTo(mutableSetOf()) { it.key }
