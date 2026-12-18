package com.theoriacodex.app.viewer

import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerPageState
import com.theoriacodex.app.viewer.state.ViewerReadSpread
import com.theoriacodex.app.viewer.state.readThroughIndex
import com.theoriacodex.domain.model.Post

@Composable
internal fun ViewerReadReport(
    postPage: Int,
    pageState: ViewerPageState,
    units: ViewerUnits,
    mediaPagerState: PagerState,
    frame: ViewerFrame,
    postPagerState: PagerState,
    controls: ViewerControls,
    swipe: ViewerSwipeController,
    onAction: (ViewerAction) -> Unit,
    onVisibleMediaChanged: ((Post, Int, Float?) -> Unit)?,
) {
    val currentPostIndex = frame.navigation.currentIndex
    val selected = frame.selection.mediaIndex
    val current = postPage == currentPostIndex
    val paintedEnd = units.paintedEnd(pageState, selected)
    LaunchedEffect(
        mediaPagerState.settledPage, currentPostIndex, selected.takeIf { current }, pageState.pendingMediaIndex, swipe.dragging, swipe.settling, units,
        paintedEnd, pageState.readThroughIndex,
    ) {
        if (swipe.settling || swipe.dragging || pageState.pendingMediaIndex != null) return@LaunchedEffect
        val settled = mediaPagerState.settledPage
        if (settled >= units.count) return@LaunchedEffect
        if (current && settled == units.unitOf(selected)) report(pageState, frame, selected, paintedEnd, onAction, onVisibleMediaChanged)
        if (postPage == postPagerState.currentPage) controls.markPassiveInteraction()
    }
}

private fun report(
    pageState: ViewerPageState,
    frame: ViewerFrame,
    selected: Int,
    paintedEnd: Int,
    onAction: (ViewerAction) -> Unit,
    onVisibleMediaChanged: ((Post, Int, Float?) -> Unit)?,
) {
    val session = frame.uiState.session
    if (session != null && paintedEnd > pageState.readThroughIndex) {
        onAction(ViewerAction.SpreadRead(session, pageState.post.id, ViewerReadSpread(selected, paintedEnd)))
    } else {
        onVisibleMediaChanged?.invoke(pageState.post, pageState.readThroughIndex + 1, null)
    }
}
