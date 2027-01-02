package com.theoriacodex.app.viewer

import com.theoriacodex.app.ui.components.rememberTouchExplorationEnabled
import com.theoriacodex.app.ui.components.windowIsSidewaysPhone
import com.theoriacodex.app.viewer.state.advancing
import com.theoriacodex.app.viewer.state.queueOwner
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.getValue
import android.content.res.Configuration
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.comments.ViewerComments
import com.theoriacodex.app.media.isVideoMediaRef
import com.theoriacodex.app.viewer.state.ViewerBlocker
import com.theoriacodex.app.viewer.state.ViewerChromeState
import com.theoriacodex.app.viewer.state.ViewerPanel
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerSessionIdentity
import com.theoriacodex.app.viewer.state.ViewerUiState
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.PageLayout
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import kotlinx.coroutines.flow.collectLatest

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ViewerScreen(
    uiState: ViewerUiState,
    chrome: State<ViewerChromeState>,
    host: ViewerScreenHost,
    config: ViewerScreenConfig = ViewerScreenConfig(),
    saveToCodexQuery: Query? = null,
    saveFromForYou: Boolean = false,
    canLoadMoreFromSource: Boolean = false,
    loadingMoreFromSource: Boolean = false,
    contextActions: ViewerContextActions = ViewerContextActions(),
    relatedShelf: ViewerRelatedShelf = ViewerRelatedShelf.None,
    comments: ViewerComments = ViewerComments.None,
    trail: ViewerTrail = ViewerTrail.None,
) {
    val returnProgress = rememberViewerReturnProgress()
    val returning = LocalViewerReturnTransition.current?.requestFor(LocalViewerEntryId.current) != null
    val opening by remember(returning, returnProgress) { derivedStateOf { !returning && returnProgress.value > 0f } }
    val dismissDrag = remember { ViewerDismissDrag() }
    val activity = LocalContext.current.viewerActivity()
    val quality = rememberViewerVideoQuality(config.videoQuality, host.onVideoQualitySelected)
    val qualityHeight = remember(uiState.currentMedia?.key) { mutableStateOf<Int?>(null) }
    val session = rememberPresentedSession(uiState.session)
    val pendingPostId = remember(session) { mutableStateOf<PostId?>(null) }
    val navigation = remember(uiState.pages, uiState.stream, uiState.currentPageIndex, uiState.related.navigation, uiState.related.extraPostIds, uiState.queue, uiState.queueOwner, pendingPostId.value) {
        viewerPostNavigation(uiState, pendingPostId.value)
    }
    val posts = remember(navigation.pages) { navigation.pages.map { it.post } }
    val videoPositions = rememberViewerVideoPositions(session, uiState.series)
    if (posts.isEmpty()) {
        ViewerNoPosts()
        return
    }
    val saveContext = remember(saveToCodexQuery, saveFromForYou) { ViewerSaveContext(saveToCodexQuery, saveFromForYou) }
    CompositionLocalProvider(
        LocalViewerInstantSeek provides config.instantSeek,
        LocalViewerActivityClock provides rememberViewerActivityClock(activity),
    ) {
        ViewerLoadedScreen(
            uiState, chrome, session, navigation, posts, returnProgress, returning, opening, dismissDrag, activity, quality, qualityHeight, pendingPostId,
            videoPositions, host, config, saveContext, canLoadMoreFromSource, loadingMoreFromSource, contextActions,
            relatedShelf, comments, trail,
        )
    }
}

@Composable
internal fun rememberPresentedSession(current: ViewerSessionIdentity?): ViewerSessionIdentity? {
    val presented = remember { object { var last = current } }
    if (current != null) presented.last = current
    return presented.last
}

@Composable
private fun ViewerLoadedScreen(
    uiState: ViewerUiState,
    chrome: State<ViewerChromeState>,
    session: ViewerSessionIdentity?,
    navigation: ViewerPostNavigation,
    posts: List<Post>,
    returnProgress: State<Float>,
    returning: Boolean,
    opening: Boolean,
    dismissDrag: ViewerDismissDrag,
    activity: ViewerHostActivity?,
    quality: MutableState<com.theoriacodex.domain.model.VideoQuality>,
    qualityHeight: MutableState<Int?>,
    pendingPostId: MutableState<PostId?>,
    videoPositions: ViewerVideoPositions,
    host: ViewerScreenHost,
    config: ViewerScreenConfig,
    saveContext: ViewerSaveContext,
    canLoadMoreFromSource: Boolean,
    loadingMoreFromSource: Boolean,
    contextActions: ViewerContextActions,
    relatedShelf: ViewerRelatedShelf,
    comments: ViewerComments,
    trail: ViewerTrail,
) {
    val onAction = host.onAction
    val readReturnProgress = remember(returnProgress) { { returnProgress.value } }
    val inPictureInPicture = activity?.viewerPictureInPictureActive == true
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val scope = rememberCoroutineScope()
    val activityClock = LocalViewerActivityClock.current
    val screen = remember(activityClock) { ViewerScreenState(activityClock) }
    DisposableEffect(screen) { onDispose { screen.trailForks.close() } }
    val postPagerState = key(session, navigation.branchAnchor) {
        rememberPagerState(initialPage = navigation.currentIndex, pageCount = { posts.size })
    }
    LaunchedEffect(posts, navigation.currentIndex, videoPositions) { videoPositions.retainAround(posts.map { it.id }, navigation.currentIndex) }
    val viewerTransform = remember(session, uiState.currentMedia?.key, uiState.controls.slideshow) { mutableStateOf(ViewerTransformState()) }
    val selection = rememberViewerSelection(uiState, navigation.pages[navigation.currentIndex], config.pixivUgoiraClient != null, screen.imageSession)
    WarmViewerPageThumbnails(
        selection.post.id, selection.overviewItems, selection.mediaIndex, uiState.currentMediaSettled, firstMediaWaitMs(uiState.series),
    )
    ViewerTrailReplay(trail, selection.post, screen.trailForks)
    val levelControls = rememberViewerLevelControls(!inPictureInPicture, restoreVolume = selection.media?.let(::isVideoMediaRef) == true && !uiState.overviewVisible)
    val touchExplorationEnabled = rememberTouchExplorationEnabled()
    val chromeVisible = rememberViewerChromeVisible(chrome, uiState, touchExplorationEnabled, inPictureInPicture, returning, opening, dismissDrag)
    val chromeStage = rememberViewerChromeStage(chromeVisible)
    val controls = rememberViewerControls(onAction, screen, uiState.overviewVisible, chromeVisible, opening, returning, rememberUpdatedState(uiState.closing))
    val frame = rememberViewerFrame(uiState, navigation, posts, selection, chromeVisible, chromeStage, opening, returning, inPictureInPicture, touchExplorationEnabled, isLandscape)
    val flingVelocity = with(LocalDensity.current) { VIEWER_FLING_VELOCITY.toPx() }
    val swipe = rememberViewerSwipe(frame, postPagerState, config, screen, controls, flingVelocity, scope, videoPositions, onAction)
    val source = ViewerSourceSize(navigation.originalPosts.size, canLoadMoreFromSource, loadingMoreFromSource)
    val loadMoreFromStrip = rememberViewerChannel(uiState, screen, inPictureInPicture, source, onAction)
    ViewerFrameEffects(
        frame, screen, controls, swipe, dismissDrag, postPagerState, pendingPostId, canLoadMoreFromSource,
        loadingMoreFromSource, loadMoreFromStrip, onAction, host.onVisiblePostChanged.takeIf { trail.replay == null }, config,
    )
    SideEffect { screen.activeTracks.choice = uiState.controls.episode }
    val viewerAccent = rememberViewerAccent(selection.post, navigation.currentIndex, posts, postPagerState, enabled = !opening && !returning)
    CompositionLocalProvider(
        LocalViewerAccent provides viewerAccent,
        LocalViewerHoldScrub provides remember { ViewerHoldScrub() },
        LocalViewerActiveTracks provides screen.activeTracks.takeIf { frame.watching },
        LocalViewerPlayingVideos provides screen.playingVideos,
    ) {
        ViewerBackdrop(returnProgress, dismissDrag, viewerKeepsScreenOn(frame, screen), onTouch = rememberViewerTouch(screen, uiState, host.onAction)) {
            ViewerChromeInsets(selection, frame.watching, chromeVisible, unlockVisible = screen.showsUnlock(frame), Modifier.besideInfoPanel(uiState, config)) {
                ViewerContentSurface(
                    frame, postPagerState, viewerTransform, screen, controls, swipe, dismissDrag, levelControls,
                    readReturnProgress, flingVelocity, quality, qualityHeight, videoPositions, host, config, scope,
                )
                ViewerChromeOverlays(
                    frame, postPagerState, screen, controls, swipe, activity, quality, qualityHeight, pendingPostId, host, config,
                    loadMoreFromStrip, relatedShelf, comments, saveContext, trail,
                )
            }
        }
    }
    val grabber = rememberViewerPictureGrabber(videoPositions, dismissing = frame.leaving)
    if (uiState.controls.panel == ViewerPanel.INFO && !inPictureInPicture) {
        ViewerInfoSheet(selection, controls, host, config, uiState.series, videoPositions, saveContext.query, contextActions, comments, trail, grabber)
    }
    if (uiState.controls.panel == ViewerPanel.UP_NEXT && !inPictureInPicture) ViewerUpNextSheet(controls)
}

@Composable
private fun ViewerChromeInsets(
    selection: ViewerSelection,
    watching: Boolean,
    chromeVisible: State<Boolean>,
    unlockVisible: Boolean,
    modifier: Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val visible = chromeVisible.value
    val timelineInset = viewerTimelineInset(visible, watching)
    val bottomRowHeight = if (watching) VIEWER_EPISODE_CONTROLS_HEIGHT else VIEWER_POST_STRIP_HEIGHT
    CompositionLocalProvider(
        LocalViewerTimelineInset provides timelineInset,
        LocalViewerSubtitleBottomLift provides if (unlockVisible) viewerUnlockHeight() else viewerFooterHeight(selection, visible, bottomRowHeight, timelineInset),
    ) { Box(modifier.fillMaxSize(), content = content) }
}

@Composable
private fun Modifier.besideInfoPanel(uiState: ViewerUiState, config: ViewerScreenConfig): Modifier {
    val beside = uiState.controls.panel == ViewerPanel.INFO && windowIsSidewaysPhone() &&
        config.readingModeOf(uiState.currentPage, uiState.series) != GalleryReadingMode.VERTICAL
    val covered = PaddingValues(end = VIEWER_INFO_PANEL_WIDTH)
    return if (beside) padding(covered).consumeWindowInsets(covered) else this
}

@Composable
private fun viewerTimelineInset(chromeVisible: Boolean, watching: Boolean): androidx.compose.ui.unit.Dp = when {
    !chromeVisible -> 0.dp
    watching -> WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    else -> viewerDockInset()
}

@Composable
private fun ViewerContentSurface(
    frame: ViewerFrame,
    postPagerState: androidx.compose.foundation.pager.PagerState,
    viewerTransform: MutableState<ViewerTransformState>,
    screen: ViewerScreenState,
    controls: ViewerControls,
    swipe: ViewerSwipeController,
    dismissDrag: ViewerDismissDrag,
    levelControls: ViewerLevelControls,
    readReturnProgress: () -> Float,
    flingVelocity: Float,
    quality: MutableState<com.theoriacodex.domain.model.VideoQuality>,
    qualityHeight: MutableState<Int?>,
    videoPositions: ViewerVideoPositions,
    host: ViewerScreenHost,
    config: ViewerScreenConfig,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    if (frame.mediaOverviewVisible) {
        ViewerOverview(frame, config, controls, host)
    } else {
        ViewerPostPagerSurface(
            frame, postPagerState, viewerTransform, screen, controls, swipe, dismissDrag, levelControls, readReturnProgress, flingVelocity,
            quality.value, qualityHeight.value, videoPositions, host, config, scope,
            modifier = if (frame.locked) Modifier.clearAndSetSemantics {} else Modifier,
        )
    }
}

@Composable
private fun rememberViewerChromeVisible(
    chrome: State<ViewerChromeState>,
    uiState: ViewerUiState,
    touchExplorationEnabled: Boolean,
    inPictureInPicture: Boolean,
    returning: Boolean,
    opening: Boolean,
    dismissDrag: ViewerDismissDrag,
): State<Boolean> {
    val locked = uiState.controls.locked && uiState.series is ViewerSeries.Watching
    val tuning = uiState.controls.panel == ViewerPanel.SUBTITLE_TUNING
    val allowed by rememberUpdatedState(!locked && !tuning && !inPictureInPicture && !returning && !opening)
    val held by rememberUpdatedState(touchExplorationEnabled || uiState.controls.clip != null)
    return remember(chrome, dismissDrag) { derivedStateOf { allowed && (held || chrome.value.visible) && !dismissDrag.active } }
}

private class ViewerSourceSize(val loaded: Int, val canLoadMore: Boolean, val loading: Boolean)

@Composable
private fun rememberViewerChannel(
    uiState: ViewerUiState,
    screen: ViewerScreenState,
    inPictureInPicture: Boolean,
    source: ViewerSourceSize,
    onAction: (ViewerAction) -> Unit,
): () -> Unit {
    ViewerChannelEffects(uiState, screen, inPictureInPicture, onAction)
    LaunchedEffect(uiState.controls.slideshow) { if (uiState.controls.slideshow) screen.verticalGalleries.values.forEach { it.resetZoom() } }
    val waiting = uiState.advancing && uiState.channel.finishedAtMs != null
    val loadMore = rememberViewerLoadMore(source.loaded, source.canLoadMore, source.loading, waiting, onAction)
    LaunchedEffect(waiting, source.loading) { if (waiting) loadMore() }
    return loadMore
}

@Composable
private fun rememberViewerLoadMore(
    postCount: Int,
    canLoadMoreFromSource: Boolean,
    loadingMoreFromSource: Boolean,
    channelWaiting: Boolean,
    onAction: (ViewerAction) -> Unit,
): () -> Unit {
    val requestedAtSize = remember(postCount) { mutableIntStateOf(-1) }
    return {
        if (!loadingMoreFromSource && canLoadMoreFromSource && (requestedAtSize.intValue != postCount || channelWaiting)) {
            requestedAtSize.intValue = postCount
            onAction(ViewerAction.LoadMore)
        }
    }
}

@Composable
private fun rememberViewerTouch(screen: ViewerScreenState, uiState: ViewerUiState, onAction: (ViewerAction) -> Unit): (Boolean) -> Unit {
    val advancing by rememberUpdatedState(uiState.advancing)
    val dispatch by rememberUpdatedState(onAction)
    return remember(screen) {
        { down ->
            screen.activityClock.tick()
            if (advancing) dispatch(ViewerAction.SetBlocker(ViewerBlocker.TOUCHING, down))
        }
    }
}

@Composable
private fun ViewerBackdrop(
    returnProgress: State<Float>,
    dismissDrag: ViewerDismissDrag,
    keepScreenOn: Boolean,
    onTouch: (Boolean) -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(if (keepScreenOn) Modifier.keepScreenOn() else Modifier)
            .pointerInput(onTouch) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    onTouch(true)
                    try {
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                        } while (event.changes.any { it.pressed })
                    } finally {
                        onTouch(false)
                    }
                }
            }
            .drawBehind {
                drawRect(Color.Black.copy(alpha = (1f - returnProgress.value) * (1f - VIEWER_DISMISS_DIM * dismissDrag.progress)))
            },
        content = content,
    )
}

@Composable
private fun ViewerOverview(
    frame: ViewerFrame,
    config: ViewerScreenConfig,
    controls: ViewerControls,
    host: ViewerScreenHost,
) {
    val selection = frame.selection
    val page = frame.navigation.pages[frame.navigation.currentIndex]
    val readingModes = ViewerReadingModeChoice(
        selected = config.readingModeOf(page, frame.uiState.series),
        available = GalleryReadingMode.entries.filter { it != GalleryReadingMode.VERTICAL || page.verticalReadingAvailable() },
        onSelect = { mode ->
            host.onGalleryReadingModeSelected(selection.post.id, mode)
            controls.markPassiveInteraction()
        },
    )
    ViewerMediaOverviewGrid(
        post = selection.post,
        items = selection.overviewItems,
        selectedMediaIndex = selection.mediaIndex,
        onMediaSelected = { mediaIndex ->
            controls.jumpToMedia(selection.post.id, mediaIndex)
            controls.setOverviewVisible(false)
        },
        modifier = Modifier.fillMaxSize(),
        readingModes = readingModes,
        pageLayouts = pageLayoutChoice(frame, config, controls, host),
    )
}

private fun pageLayoutChoice(
    frame: ViewerFrame, config: ViewerScreenConfig, controls: ViewerControls, host: ViewerScreenHost,
): ViewerPageLayoutChoice? {
    val page = frame.navigation.pages[frame.navigation.currentIndex]
    val series = frame.uiState.series
    if (!config.spreadsApply(page, series, frame.isLandscape)) return null
    return ViewerPageLayoutChoice(config.pageLayouts[page.post.id] ?: PageLayout.SINGLE) { layout ->
        host.onPageLayoutSelected(page.post.id, layout)
        controls.markPassiveInteraction()
    }
}

@Composable
private fun ViewerNoPosts() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        Text("No posts to view", color = MaterialTheme.colorScheme.onBackground)
    }
}

internal const val VIEWER_CHROME_STAGE_TOP_BAR = 1
internal const val VIEWER_CHROME_STAGE_TIMELINE = 2
internal const val VIEWER_CHROME_STAGE_STRIPS = 3

@Composable
internal fun rememberViewerChromeStage(visible: State<Boolean>): State<Int> {
    val revealed = remember(visible) {
        mutableIntStateOf(if (Snapshot.withoutReadObservation { visible.value }) VIEWER_CHROME_STAGE_STRIPS else 0)
    }
    LaunchedEffect(visible) {
        snapshotFlow { visible.value }.collectLatest { shown ->
            if (!shown) revealed.intValue = 0
            while (shown && revealed.intValue < VIEWER_CHROME_STAGE_STRIPS) {
                withFrameNanos { }
                revealed.intValue += 1
            }
        }
    }
    return remember(visible) { derivedStateOf { if (visible.value) revealed.intValue else 0 } }
}

private const val VIEWER_DISMISS_DIM = 0.7f
