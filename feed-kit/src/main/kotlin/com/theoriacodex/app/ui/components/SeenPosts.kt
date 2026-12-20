package com.theoriacodex.app.ui.components

import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridLayoutInfo
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.theoriacodex.app.ui.LocalTabShown
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

@Composable
fun SeenPostsEffect(
    grid: LazyStaggeredGridState,
    tracked: Set<PostId>,
    onSeen: suspend (Set<PostId>) -> Unit,
    visit: Any?,
    covered: () -> Boolean = { false },
) {
    val tabShown = LocalTabShown.current
    val hidden by rememberUpdatedState(covered)
    val byKey = remember(tracked) { tracked.associateBy(::feedPostItemKey) }
    val targets by rememberUpdatedState(byKey)
    val report by rememberUpdatedState(onSeen)
    val memory = viewModel(key = "seen-posts") { SeenPostsMemory() }
    LaunchedEffect(grid, memory, visit) {
        val shown = memory.of(visit)
        val reported = mutableSetOf<PostId>()
        val pending = mutableSetOf<PostId>()
        suspend fun flush() {
            if (pending.isEmpty()) return
            val batch = pending.toSet()
            pending.clear()
            reported += batch.filter { feedPostItemKey(it) in targets }
            withContext(NonCancellable) { report(batch) }
        }
        try {
            snapshotFlow {
                val current = targets
                if (!tabShown() || hidden()) Triple(false, null, current)
                else Triple(grid.isScrollInProgress, grid.layoutInfo.mostlyVisibleKeys(), current)
            }
                .collect { (scrolling, visible, tracking) ->
                    reported.retainAll { feedPostItemKey(it) in tracking }
                    if (visible != null) {
                        shown.addAll(visible)
                        pending += tracking.filterKeys(shown::contains).values - reported
                    }
                    if (!scrolling) flush()
                }
        } finally {
            flush()
        }
    }
}

private class SeenPostsMemory : ViewModel() {
    private var visit: Any? = Unvisited
    private val shown = mutableSetOf<Any>()

    fun of(next: Any?): MutableSet<Any> {
        if (next != visit) {
            visit = next
            shown.clear()
        }
        return shown
    }

    private object Unvisited
}

internal fun LazyStaggeredGridLayoutInfo.mostlyVisibleKeys(): Set<Any> = visibleItemsInfo.filter { item ->
    val visible = minOf(item.offset.y + item.size.height, viewportEndOffset) - maxOf(item.offset.y, viewportStartOffset)
    val target = minOf(item.size.height, viewportEndOffset - viewportStartOffset)
    visible > 0 && visible * 2 >= target
}.mapTo(mutableSetOf()) { it.key }
