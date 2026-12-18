package com.theoriacodex.app.viewer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.app.media.isVideoMediaRef
import com.theoriacodex.app.ui.motion.TheoriaHaptics
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.loopsPlayback
import com.theoriacodex.app.viewer.state.ViewerEpisodeChoice
import com.theoriacodex.app.viewer.state.ViewerSessionIdentity
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerPageState
import com.theoriacodex.app.viewer.state.ViewerReadSpread
import com.theoriacodex.app.viewer.state.readThroughIndex
import com.theoriacodex.app.viewer.state.ViewerPanel
import com.theoriacodex.app.viewer.state.ViewerResolutionState
import com.theoriacodex.app.viewer.state.loadingChapterPages
import com.theoriacodex.domain.model.SubtitleTuning
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.PageLayout
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
internal fun ViewerPostPagerSurface(
    frame: ViewerFrame,
    postPagerState: PagerState,
    viewerTransform: MutableState<ViewerTransformState>,
    screen: ViewerScreenState,
    controls: ViewerControls,
    swipe: ViewerSwipeController,
    dismissDrag: ViewerDismissDrag,
    levelControls: ViewerLevelControls,
    readReturnProgress: () -> Float,
    flingVelocity: Float,
    quality: com.theoriacodex.domain.model.VideoQuality,
    qualityHeight: Int?,
    videoPositions: ViewerVideoPositions,
    host: ViewerScreenHost,
    config: ViewerScreenConfig,
    scope: CoroutineScope,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val selection = frame.selection
    val zoomed by remember(viewerTransform) { derivedStateOf { viewerTransform.value.isZoomed } }
    val vertical = config.readingModeOf(frame.uiState.currentPage, frame.uiState.series) == GalleryReadingMode.VERTICAL
    val verticalGallery = screen.verticalGalleries[selection.post.id]?.takeIf { vertical }
    val layoutZoomed = if (vertical) verticalGallery?.zoomed == true else zoomed
    val reservedBottom = if (selection.reservesTimeline && frame.chromeVisible) {
        with(LocalDensity.current) { (VIEWER_TIMELINE_HEIGHT + LocalViewerTimelineInset.current).toPx() }
    } else 0f
    Box(
        modifier.fillMaxSize()
            .viewerGestures(
                ViewerGestureConfig(
                    enabled = !layoutZoomed && !frame.inPictureInPicture && !frame.touchExplorationEnabled &&
                        !frame.leaving && !frame.opening && !frame.locked && !frame.clipping,
                    levels = levelControls,
                    volumeAdjustable = selection.media?.let(::isVideoMediaRef) == true,
                    holdScrub = LocalViewerHoldScrub.current,
                    reservedBottomPx = reservedBottom,
                    verticalScroll = verticalGallery?.scrollGesture(pagesPending = frame.uiState.currentPage?.loadingChapterPages(frame.uiState.series) == true),
                ),
                viewerGestureHandler(
                    swipe, dismissDrag, controls, haptics, flingVelocity, scope, frame.uiState.controls.slideshow,
                    openNextChapter = verticalChapterOpener(frame, swipe, config).takeIf { vertical },
                ),
            )
            .graphicsLayer { translationX = swipe.edgeOffset },
    ) {
        key(postPagerState) {
            HorizontalPager(
                state = postPagerState,
                key = { index -> encodeViewerPostId(frame.posts[index].id) },
                userScrollEnabled = false,
                reverseLayout = config.readingModeOf(frame.uiState.currentPage, frame.uiState.series).reversed,
                modifier = Modifier.fillMaxSize(),
            ) { postPage ->
                Box(Modifier.fillMaxSize()) {
                    ViewerPostPage(
                        postPage, frame, postPagerState, viewerTransform, screen, controls, swipe, dismissDrag, levelControls, readReturnProgress, quality,
                        qualityHeight, videoPositions, host, config,
                    )
                    if (frame.navigation.pages[postPage].loadingChapterPages(frame.uiState.series)) ChapterPagesLoading()
                }
            }
        }
    }
}

private fun viewerGestureHandler(
    swipe: ViewerSwipeController,
    dismissDrag: ViewerDismissDrag,
    controls: ViewerControls,
    haptics: HapticFeedback,
    flingVelocity: Float,
    scope: CoroutineScope,
    slideshowRunning: Boolean,
    openNextChapter: (() -> Unit)?,
) = object : ViewerGestureHandler {
    override fun onPress() {
        if (slideshowRunning) controls.stopSlideshow()
        swipe.press()
    }
    override fun onHorizontalDrag(displacement: Float) = swipe.drag(displacement)
    override fun onHorizontalRelease(displacement: Float, velocity: Float) = swipe.release(displacement, velocity)
    override fun onDismissDrag(x: Float, y: Float, height: Float) {
        val wasPast = dismissDrag.pastCommit
        dismissDrag.followPull(x, y, height)
        if (dismissDrag.pastCommit && !wasPast) haptics.performHapticFeedback(TheoriaHaptics.Threshold)
    }
    override fun onDismissRelease(velocityY: Float) {
        if (viewerDismissCommits(dismissDrag.progress, velocityY, flingVelocity)) controls.requestDismiss()
    }
    override fun onInfoSwipe() {
        if (openNextChapter != null) return openNextChapter()
        controls.setInfoSheetVisible(true)
        controls.markInteraction()
    }
    override fun onGestureEnd() {
        swipe.cancel()
        if (dismissDrag.active && !controls.dismissing) scope.launch { dismissDrag.recoil() }
    }
    override fun onLevelLimit() = haptics.performHapticFeedback(TheoriaHaptics.Limit)
    override fun onScrubStart() = controls.beginScrub()
    override fun onScrubEnd() = controls.endScrub()
}

@Composable
private fun BoxScope.ChapterPagesLoading() {
    CircularProgressIndicator(Modifier.align(Alignment.Center).semantics { contentDescription = "Loading pages" })
}

internal fun previousPostOpener(index: Int, frame: ViewerFrame, swipe: ViewerSwipeController, config: ViewerScreenConfig): (() -> Unit)? {
    val previous = frame.navigation.pages.getOrNull(index - 1) ?: return null
    return { swipe.navigateTo(ViewerHorizontalSwipeTarget(index - 1, config.entryMediaIndex(previous, frame.uiState.series, back = true))) }
}

private fun verticalChapterOpener(frame: ViewerFrame, swipe: ViewerSwipeController, config: ViewerScreenConfig): (() -> Unit)? {
    if (!frame.reading) return null
    return nextPostOpener(frame.navigation.currentIndex, frame, swipe, config) ?: {}
}

internal fun nextPostOpener(index: Int, frame: ViewerFrame, swipe: ViewerSwipeController, config: ViewerScreenConfig): (() -> Unit)? {
    val next = frame.navigation.pages.getOrNull(index + 1) ?: return null
    return { swipe.navigateTo(ViewerHorizontalSwipeTarget(index + 1, config.entryMediaIndex(next, frame.uiState.series))) }
}

@Composable
private fun ViewerVerticalPostPage(
    postPage: Int,
    pageState: ViewerPageState,
    frame: ViewerFrame,
    screen: ViewerScreenState,
    controls: ViewerControls,
    swipe: ViewerSwipeController,
    dismissDrag: ViewerDismissDrag,
    readReturnProgress: () -> Float,
    host: ViewerScreenHost,
    config: ViewerScreenConfig,
) {
    ViewerVerticalGallery(
        postPage, pageState, frame, screen, controls, host,
        dismissDrag = dismissDrag.takeIf { postPage == frame.navigation.currentIndex },
        readReturnProgress = if (postPage == frame.navigation.currentIndex) readReturnProgress else restingReturnProgress,
        onOpenNext = nextPostOpener(postPage, frame, swipe, config).takeUnless { pageState.loadingChapterPages(frame.uiState.series) },
    )
}

@Composable
private fun ViewerPostPage(
    postPage: Int,
    frame: ViewerFrame,
    postPagerState: PagerState,
    viewerTransform: MutableState<ViewerTransformState>,
    screen: ViewerScreenState,
    controls: ViewerControls,
    swipe: ViewerSwipeController,
    dismissDrag: ViewerDismissDrag,
    levelControls: ViewerLevelControls,
    readReturnProgress: () -> Float,
    quality: com.theoriacodex.domain.model.VideoQuality,
    qualityHeight: Int?,
    videoPositions: ViewerVideoPositions,
    host: ViewerScreenHost,
    config: ViewerScreenConfig,
) {
    val post = frame.posts[postPage]
    val pageState = frame.navigation.pages[postPage]
    if (config.readingModeOf(pageState, frame.uiState.series) == GalleryReadingMode.VERTICAL) {
        return ViewerVerticalPostPage(postPage, pageState, frame, screen, controls, swipe, dismissDrag, readReturnProgress, host, config)
    }
    val knownDurationMs by remember(post, host.durations) { host.durations.observe(post) }.collectAsStateWithLifecycle(null)
    val units = rememberViewerUnits(pageState, config.shownPageLayout(post.id, frame.isLandscape), swipe.settling || swipe.dragging)
    val plan = config.mediaPagerPlan(pageState, units, postPage, frame, screen)
    val mediaPagerState = rememberMediaPager(screen, post.id, units, plan, swiping = swipe.settling || swipe.dragging)
    ViewerPostPageEffects(postPage, post, pageState, units, plan.restingPage, mediaPagerState, frame, postPagerState, screen, controls, swipe, host.onAction, host.onVisibleMediaChanged)
    val pageTurn = rememberViewerPageTurn(config.readingModeOf(pageState, frame.uiState.series), pageState.media.size, frame, swipe)
    HorizontalPager(
        state = mediaPagerState,
        userScrollEnabled = false,
        reverseLayout = pageTurn.mode.reversed,
        modifier = Modifier.fillMaxSize(),
        key = units::leadOf,
    ) { unit ->
        val mediaPage = units.leadOf(unit)
        if (mediaPage >= pageState.media.size) return@HorizontalPager ViewerChapterCardPage(
            postPage, mediaPage, frame, controls, dismissDrag, readReturnProgress, levelControls, host.onAction, pageTurn,
        )
        val shown = pageState.media[mediaPage]
        val media = shown.ref
        val active = postPage == frame.navigation.currentIndex && unit == units.unitOf(frame.selection.mediaIndex) &&
            !controls.showsChapterCard(frame)
        ViewerMediaPage(
            post = post,
            media = media,
            spread = host.rememberSpread(frame, pageState, units.partnerOf(unit), pageTurn.mode.reversed, controls),
            returnProgress = if (active) readReturnProgress else restingReturnProgress,
            dismissDrag = dismissDrag.takeIf { active },
            mediaIndex = mediaPage,
            controls = viewerRendererControls(
                frame, shown.key, active, swipe.loadTarget?.let { it.postIndex == postPage && units.unitOf(it.mediaIndex) == unit } == true, shown.loadGeneration,
                expectedDurationMs = knownDurationMs?.takeIf { carriesPostDuration(post, media) },
            ),
            events = host.rememberPageEvents(frame, shown.key, shown.loadGeneration, controls, post, media),
            transform = viewerTransform,
            onTransformChanged = { viewerTransform.value = it },
            layout = ViewerMediaLayout(frame.mediaEdgeToEdge, frame.inPictureInPicture, frame.touchExplorationEnabled),
            videoOptions = host.rememberVideoOptions(
                shown.key, pageState.resolution, frame.uiState.controls.episode, frame.uiState.session, screen, quality, qualityHeight.takeIf { active }, config,
                next = frame.nextEpisodeAfter(postPage).takeIf { active },
            ),
            videoPositions = videoPositions,
            levelControls = levelControls,
            mediaError = frame.uiState.mediaError.takeIf { active }?.takeIf { it.mediaKey?.let { failed -> failed.postId == post.id && units.unitOf(failed.mediaIndex) == unit } == true },
            pixivUgoiraClient = config.pixivUgoiraClient,
            onAction = host.onAction,
            onInteraction = { controls.markInteraction() },
            onPassiveInteraction = { controls.markPassiveInteraction() },
            onToggleChrome = { controls.toggleChrome() },
            imageSession = screen.imageSession,
            onRequestMediaRecovery = host.onRequestMediaRecovery,
            pageTurn = pageTurn,
        )
    }
}

@Composable
private fun ViewerScreenHost.rememberSpread(
    frame: ViewerFrame,
    pageState: ViewerPageState,
    partner: Int?,
    rightToLeft: Boolean,
    controls: ViewerControls,
): ViewerSpread? {
    if (partner == null) return null
    val media = pageState.media[partner]
    val events = rememberPageEvents(frame, media.key, media.loadGeneration, controls, pageState.post, media.ref)
    val shown = ViewerSpreadPartner(media.ref, media.key, events, media.loadGeneration)
    return ViewerSpread(shown, spreadRatios(pageState, partner - 1, partner), rightToLeft)
}

@Composable
private fun rememberMediaPager(screen: ViewerScreenState, postId: PostId, units: ViewerUnits, plan: ViewerMediaPagerPlan, swiping: Boolean): PagerState {
    val state = rememberPagerState(
        initialPage = screen.pendingMediaJumpByPost[postId]?.let(units::unitOf) ?: plan.restingPage,
        pageCount = { plan.pageCount },
    )
    val pagedBy = remember(state) { arrayOf(units) }
    SideEffect {
        if (pagedBy[0] != units) {
            pagedBy[0] = units
            if (!swiping) state.requestScrollToPage(plan.restingPage)
        }
    }
    DisposableEffect(postId, state, units) {
        val shown = ViewerMediaPager(state, units)
        screen.mediaPagers[postId] = shown
        onDispose { if (screen.mediaPagers[postId] === shown) screen.mediaPagers.remove(postId) }
    }
    return state
}

@Composable
private fun rememberViewerPageTurn(mode: GalleryReadingMode, shownPages: Int, frame: ViewerFrame, swipe: ViewerSwipeController): ViewerPageTurn {
    val turnable = viewerTapTurnable(frame.uiState.series, shownPages) && !frame.leaving && !frame.opening
    return remember(swipe, mode, turnable) { ViewerPageTurn(mode, turnable, swipe::turn) }
}

@Composable
private fun ViewerChapterCardPage(
    postPage: Int,
    mediaPage: Int,
    frame: ViewerFrame,
    controls: ViewerControls,
    dismissDrag: ViewerDismissDrag,
    readReturnProgress: () -> Float,
    levelControls: ViewerLevelControls,
    onAction: (ViewerAction) -> Unit,
    pageTurn: ViewerPageTurn,
) {
    val series = frame.uiState.series as? ViewerSeries.Reading ?: return
    val post = frame.posts[postPage]
    val active = postPage == frame.navigation.currentIndex && controls.showsChapterCard(frame)
    val gestures = Modifier.viewerMediaGestures(
        mediaKey = ViewerMediaKey(post.id, mediaPage), active = active && !frame.inPictureInPicture, seekable = false,
        zoomed = false, chromeVisible = frame.chromeVisible, touchExplorationEnabled = frame.touchExplorationEnabled,
        actions = ViewerMediaGestureActions(
            seek = {}, zoom = null,
            toggleControls = { controls.toggleChrome() },
            showInfo = { onAction(ViewerAction.ShowPanel(ViewerPanel.INFO)); controls.markInteraction() },
            turn = pageTurn.go.takeIf { pageTurn.turnable },
        ),
        readingMode = pageTurn.mode,
        description = null,
    )
    Box(Modifier.fillMaxSize()) {
        ViewerChapterCard(
            post, frame.posts.getOrNull(postPage + 1), series,
            Modifier.graphicsLayer { alpha = 1f - if (active) readReturnProgress().coerceIn(0f, 1f) else 0f }
                .viewerDismissDrag(dismissDrag.takeIf { active }, if (active) readReturnProgress else restingReturnProgress)
                .then(gestures),
        )
        if (active && !frame.inPictureInPicture) ViewerLevelFeedbackOverlay(levelControls, Modifier.matchParentSize())
    }
}

@Composable
private fun ViewerScreenHost.rememberPageEvents(
    frame: ViewerFrame,
    key: ViewerMediaKey,
    loadGeneration: Long,
    controls: ViewerControls,
    post: Post,
    media: ImageRef,
): ViewerRendererEvents {
    val session = frame.uiState.session
    val series = frame.uiState.series
    val clipping = frame.clipping
    return remember(session, key, loadGeneration, this, controls, post, media, series, clipping) {
        pageEvents(ViewerPageEventsInput(session, key, loadGeneration, post, media, series, clipping), controls::onTimelineInteractionChanged)
    }
}

internal class ViewerPageEventsInput(
    val session: ViewerSessionIdentity?, val key: ViewerMediaKey, val loadGeneration: Long, val post: Post, val media: ImageRef,
    val series: ViewerSeries?, val clipping: Boolean,
)

internal fun ViewerScreenHost.pageEvents(input: ViewerPageEventsInput, onTimeline: (Boolean) -> Unit): ViewerRendererEvents = with(input) {
    viewerRendererEvents(
        session = session, key = key, generation = loadGeneration,
        onAction = onAction, onPlaybackProgress = episodeProgress(series, post, session).takeUnless { clipping },
        onTimelineInteractionActiveChanged = onTimeline,
        onDurationKnown = { duration -> if (carriesPostDuration(post, media)) durations.onPlayerDuration(post, duration) },
    )
}

@Composable
private fun ViewerScreenHost.rememberVideoOptions(
    key: ViewerMediaKey,
    resolution: ViewerResolutionState,
    episode: ViewerEpisodeChoice,
    session: ViewerSessionIdentity?,
    screen: ViewerScreenState,
    quality: com.theoriacodex.domain.model.VideoQuality,
    qualityHeight: Int?,
    config: ViewerScreenConfig,
    next: ViewerNextEpisode?,
): ViewerVideoOptions = remember(key, resolution, episode, session, screen, quality, qualityHeight, config.playbackDiagnosticsEnabled, config.mediaLookup, config.subtitleSizePercent, this, next) {
    ViewerVideoOptions(
        quality, qualityHeight, episode.streamLabelFor(key), resolution.terminalMessage(), config.playbackDiagnosticsEnabled, config.mediaLookup,
        ViewerEpisodeOptions(screen.streamAttempts.forSession(session), episode.pickedStream(key), resolution.resolvedAtMs, { label ->
            onAction(ViewerAction.FallBackToStream(key, label))
        }, next),
        SubtitleTuning(config.subtitleSizePercent, episode.subtitleDelayMs),
        resolution = resolution.status,
    )
}

internal fun ViewerScreenHost.episodeProgress(series: ViewerSeries?, post: Post, session: ViewerSessionIdentity?): ((ViewerPlaybackProgress) -> Unit)? =
    onPlaybackProgress?.takeIf { series is ViewerSeries.Watching }?.let { report -> { progress -> report(post, progress, session) } }

private fun ViewerResolutionState.terminalMessage(): String? = takeIf { it.status == com.theoriacodex.app.viewer.state.ViewerResolutionStatus.FAILED && !it.recoverable }
    ?.message

internal fun viewerRendererControls(
    frame: ViewerFrame, key: ViewerMediaKey, active: Boolean, preloading: Boolean, loadGeneration: Long, expectedDurationMs: Long?,
): ViewerRendererControls {
    val controls = frame.uiState.controls
    val watching = frame.watching
    val clip = controls.clip?.takeIf { active && it.mediaKey == key }
    return ViewerRendererControls(
        isActive = active,
        isPlaying = controls.playback.playing,
        isPreloading = preloading,
        showControls = (active || preloading) && frame.chromeStage.value >= VIEWER_CHROME_STAGE_TIMELINE,
        showPassiveProgress = active && !watching && !frame.inPictureInPicture && !frame.chromeVisible,
        loopPlayback = frame.uiState.loopsPlayback,
        repeatsAtEnd = frame.videoRepeats || clip != null,
        playbackRate = closestViewerPlaybackRate(controls.playback.playbackRate).speed,
        restartRequest = controls.playback.restartRequest,
        loadGeneration = loadGeneration,
        systemControlsReady = frame.systemControlsReady,
        expectedDurationMs = expectedDurationMs,
        showLeadingPlaybackButton = !watching,
        showSpeedChip = !watching,
        dimBackdrop = watching,
        fillScreen = watching && controls.fillScreen && frame.isLandscape && !frame.inPictureInPicture,
        clipping = clip != null,
        clip = clip?.range,
        chromeVisible = active && frame.chromeVisible,
    )
}

@Composable
private fun ViewerPostPageEffects(
    postPage: Int,
    post: Post,
    pageState: ViewerPageState,
    units: ViewerUnits,
    restingUnit: Int,
    mediaPagerState: PagerState,
    frame: ViewerFrame,
    postPagerState: PagerState,
    screen: ViewerScreenState,
    controls: ViewerControls,
    swipe: ViewerSwipeController,
    onAction: (ViewerAction) -> Unit,
    onVisibleMediaChanged: ((Post, Int, Float?) -> Unit)?,
) {
    val currentPostIndex = frame.navigation.currentIndex
    val selectedMediaIndex = frame.selection.mediaIndex
    val mediaCount = pageState.media.size
    val isCurrentPost = postPage == currentPostIndex
    val swipeActive = swipe.settling || swipe.dragging
    LaunchedEffect(restingUnit, units, mediaPagerState.pageCount, swipeActive) {
        if (!swipeActive && mediaPagerState.currentPage != restingUnit) {
            mediaPagerState.scrollToPage(restingUnit)
        }
    }
    val pendingMediaJump = screen.pendingMediaJumpByPost[post.id]
    LaunchedEffect(pendingMediaJump, units, pageState.pendingMediaIndex) {
        if (pendingMediaJump != null && pageState.pendingMediaIndex == null) {
            jumpToPendingMedia(pendingMediaJump, mediaCount, units, mediaPagerState, isCurrentPost, selectedMediaIndex, onAction)
            screen.pendingMediaJumpByPost.remove(post.id)
        }
    }
    val paintedEnd = units.paintedEnd(pageState, selectedMediaIndex)
    LaunchedEffect(
        mediaPagerState.settledPage, currentPostIndex, selectedMediaIndex.takeIf { isCurrentPost }, pageState.pendingMediaIndex, swipe.dragging, swipe.settling, units,
        paintedEnd, pageState.readThroughIndex,
    ) {
        if (swipeActive || pageState.pendingMediaIndex != null || mediaPagerState.settledPage >= units.count) return@LaunchedEffect
        if (!isCurrentPost || mediaPagerState.settledPage != units.unitOf(selectedMediaIndex)) return@LaunchedEffect
        val session = frame.uiState.session
        if (session != null && paintedEnd > pageState.readThroughIndex) {
            onAction(ViewerAction.SpreadRead(session, post.id, ViewerReadSpread(selectedMediaIndex, paintedEnd)))
        } else {
            onVisibleMediaChanged?.invoke(post, pageState.readThroughIndex + 1, null)
        }
        if (postPage == postPagerState.currentPage) controls.markPassiveInteraction()
    }
}

private suspend fun jumpToPendingMedia(
    pendingMediaJump: Int,
    mediaCount: Int,
    units: ViewerUnits,
    mediaPagerState: PagerState,
    isCurrentPost: Boolean,
    selectedMediaIndex: Int,
    onAction: (ViewerAction) -> Unit,
) {
    val hasCard = mediaPagerState.pageCount > units.count
    val target = pendingMediaJump.coerceIn(0, if (hasCard) mediaCount else mediaCount - 1)
    mediaPagerState.scrollToPage(units.unitOf(target))
    if (isCurrentPost && target < mediaCount && selectedMediaIndex != target) onAction(ViewerAction.SelectMedia(target))
}

private val restingReturnProgress = { 0f }
