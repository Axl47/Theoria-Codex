package com.theoriacodex.app.search

import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import com.theoriacodex.app.related.RelatedFeedProjection
import com.theoriacodex.app.search.state.ScrollStep
import com.theoriacodex.app.search.state.SearchAction
import com.theoriacodex.app.search.state.SearchRestorationUiState
import com.theoriacodex.app.search.state.SearchUiState
import com.theoriacodex.app.search.state.allowsScrollPersistence
import com.theoriacodex.app.search.state.openScrollRequestId
import com.theoriacodex.app.search.state.scrollStep
import com.theoriacodex.app.search.state.scrollStepAfterJump
import com.theoriacodex.app.ui.ScrollToTopOnTabReselect
import com.theoriacodex.app.ui.TopLevelDestination
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.Post
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance

@Composable
internal fun SearchScrollRestorationEffect(
    state: SearchUiState,
    projection: RelatedFeedProjection,
    gridState: LazyStaggeredGridState,
    onAction: (SearchAction) -> Unit,
    visibilityReady: Boolean = true,
) {
    val restoration = state.restoration as? SearchRestorationUiState.Restored
    val currentRestoration by rememberUpdatedState(restoration)
    val dispatch by rememberUpdatedState(onAction)
    val gridWasShowingPosts = remember(restoration?.scrollRequestId) {
        Snapshot.withoutReadObservation { gridState.layoutInfo.visibleItemsInfo.isNotEmpty() }
    }
    val gridWasAtTop = remember(restoration?.scrollRequestId) {
        Snapshot.withoutReadObservation {
            gridState.firstVisibleItemIndex == 0 && gridState.firstVisibleItemScrollOffset == 0 && !gridState.isScrollInProgress
        }
    }
    LaunchedEffect(gridState) {
        gridState.interactionSource.interactions.filterIsInstance<DragInteraction.Start>().collect {
            dispatch(SearchAction.ScrollDragged)
            currentRestoration?.let { supersedeScrollRequest(it, dispatch) }
        }
    }
    val step = state.scrollStep(visibilityReady, projection.entries.size, gridWasShowingPosts, gridWasAtTop)
    val jump = step as? ScrollStep.Jump
    val index = jump?.let { projection.gridIndexForCanonicalIndex(it.anchorIndex) }
    val beforeLayout = remember(step, projection.entries.size) {
        Snapshot.withoutReadObservation { gridState.layoutInfo.visibleItemsInfo.isEmpty() }
    }
    if (jump != null && beforeLayout) {
        DisposableEffect(gridState, jump, index) {
            gridState.requestScrollToItem(requireNotNull(index), jump.offsetPx)
            onDispose {}
        }
    }
    LaunchedEffect(step, projection.entries.size, index) {
        when (step) {
            ScrollStep.Wait -> Unit
            is ScrollStep.Finish -> dispatch(SearchAction.ScrollRestorationApplied(step.requestId))
            is ScrollStep.Jump -> {
                if (beforeLayout) {
                    snapshotFlow { gridState.layoutInfo.visibleItemsInfo.isNotEmpty() }.first { it }
                } else {
                    gridState.scrollToItem(requireNotNull(index), step.offsetPx)
                }
                val reached = gridState.firstVisibleItemIndex == index &&
                    gridState.firstVisibleItemScrollOffset == step.offsetPx
                val after = state.scrollStepAfterJump(reached, gridState.canScrollForward)
                if (after is ScrollStep.Finish) dispatch(SearchAction.ScrollRestorationApplied(after.requestId))
            }
        }
    }
}

@Composable
internal fun SearchScrollPersistenceEffect(
    queryHash: String,
    restoration: SearchRestorationUiState,
    projection: RelatedFeedProjection,
    gridState: LazyStaggeredGridState,
    onAction: (SearchAction) -> Unit,
) {
    val currentProjection by rememberUpdatedState(projection)
    val dispatch by rememberUpdatedState(onAction)
    LaunchedEffect(queryHash, restoration.allowsScrollPersistence) {
        if (!restoration.allowsScrollPersistence) return@LaunchedEffect
        snapshotFlow {
            val offset = if (gridState.isScrollInProgress) {
                Snapshot.withoutReadObservation { gridState.firstVisibleItemScrollOffset }
            } else {
                gridState.firstVisibleItemScrollOffset
            }
            currentProjection.canonicalPositionForGridIndex(gridState.firstVisibleItemIndex, offset)
        }
            .distinctUntilChanged()
            .collect { position ->
                if (position != null) {
                    dispatch(SearchAction.ScrollChanged(position.index, position.offsetPx))
                }
            }
    }
}

internal fun supersedeScrollRequest(restoration: SearchRestorationUiState, onAction: (SearchAction) -> Unit) {
    restoration.openScrollRequestId?.let { onAction(SearchAction.ScrollRestorationApplied(it)) }
}

@Composable
internal fun SearchTabReselectEffect(
    restoration: SearchRestorationUiState,
    gridState: LazyStaggeredGridState,
    onAction: (SearchAction) -> Unit,
) {
    ScrollToTopOnTabReselect(TopLevelDestination.Search) {
        supersedeScrollRequest(restoration, onAction)
        gridState.animateScrollToItem(0)
    }
}

internal suspend fun resetSearchScroll(
    visibleResults: List<Post>,
    gridState: LazyStaggeredGridState,
    restoration: SearchRestorationUiState,
    onAction: (SearchAction) -> Unit,
) {
    supersedeScrollRequest(restoration, onAction)
    if (visibleResults.isNotEmpty()) {
        runCatchingPreservingCancellation {
            gridState.scrollToItem(index = 0, scrollOffset = 0)
        }
    }
    onAction(SearchAction.ScrollChanged(0, 0))
}
