package com.theoriacodex.app.viewer

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.comments.ViewerComments
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.ui.motion.TheoriaMotion
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerPanel
import com.theoriacodex.app.viewer.state.pendingQueue
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SubtitleTuning
import kotlin.math.hypot

internal fun ViewerSeries?.topBarTitles(post: Post): Pair<String, String?> {
    if (this is ViewerSeries.Watching && !seriesTitle.isNullOrBlank()) {
        val prefix = "$seriesTitle · "
        val title = post.title
        if (title != null && title.startsWith(prefix)) {
            val episode = title.removePrefix(prefix).trim()
            return if (episode.isNotEmpty()) seriesTitle to episode else seriesTitle to null
        }
    }
    return (post.title?.takeIf { this != null } ?: post.id.source.displayName()) to null
}

@Composable
private fun ViewerDockSave(
    series: ViewerSeries?,
    post: Post,
    saveContext: ViewerSaveContext,
    screen: ViewerScreenState,
    controls: ViewerControls,
    host: ViewerScreenHost,
) {
    if (series != null) return
    ViewerSaveButton(post, saveContext, screen.saveFan, controls::markInteraction) { host.onAction(ViewerAction.Save) }
}

@Composable
private fun ViewerDockSaveRanking(frame: ViewerFrame, saveContext: ViewerSaveContext) {
    if (frame.uiState.series != null) return
    ViewerSaveRanking(saveContext, frame.selection.post, frame.navigation.neighbours.map { it.post }, active = !frame.inPictureInPicture)
}

@Composable
internal fun BoxScope.ViewerChromeOverlays(
    frame: ViewerFrame,
    postPagerState: PagerState,
    screen: ViewerScreenState,
    controls: ViewerControls,
    swipe: ViewerSwipeController,
    activity: ViewerHostActivity?,
    quality: MutableState<com.theoriacodex.domain.model.VideoQuality>,
    qualityHeight: MutableState<Int?>,
    pendingPostId: MutableState<PostId?>,
    host: ViewerScreenHost,
    config: ViewerScreenConfig,
    loadMoreFromStrip: () -> Unit,
    relatedShelf: ViewerRelatedShelf,
    comments: ViewerComments,
    saveContext: ViewerSaveContext,
    trail: ViewerTrail,
) {
    val selection = frame.selection
    val navigation = frame.navigation
    val watching = frame.watching
    OpenInfoSheetForFocusedComment(comments, selection.post, frame.uiState.controls.panel == ViewerPanel.INFO, controls)
    LaunchedEffect(selection.post.id) { screen.trailForks.follow(selection.post.id) }
    val swipingToAnotherPost = swipe.loadTarget?.let { it.postIndex != navigation.currentIndex } == true
    LaunchedEffect(swipingToAnotherPost) { if (swipingToAnotherPost) screen.trailForks.leave() }
    ViewerDockSaveRanking(frame, saveContext)
    val fadesWhileScrubbing = rememberViewerScrubFade(screen)
    val rotationOffer = rememberViewerRotation(selection, activity?.viewerRotation, config.orientationLock, host.onOrientationLockChanged)
    val episodeStream = selection.media?.viewerStream(frame.uiState.controls.episode.streamLabelFor(frame.uiState.currentMedia?.key))
    val subtitleTuning = SubtitleTuning(config.subtitleSizePercent, frame.uiState.controls.episode.subtitleDelayMs)
    val pictureInPicture = viewerPictureInPictureAction(activity, selection.post, selection.media, frame.uiState.mediaError != null)
    if (frame.clipping) {
        ViewerClipTopBar(frame.uiState.controls.clip?.range, onCancel = controls::cancelClip, onSave = {
            host.onAction(ViewerAction.SaveClip(screen.activeTracks.tracks.clipTracks(subtitleTuning)))
        }, modifier = Modifier.align(Alignment.TopCenter))
        return
    }

    ViewerBottomStackOverlay(frame, postPagerState, controls, pendingPostId, config, loadMoreFromStrip, fadesWhileScrubbing) {
        ViewerEpisodeBar(frame, controls, rotationOffer, pictureInPicture, host.onAction)
    }
    ViewerDockOverlay(watching, frame, screen, controls, activity, quality, qualityHeight, host, config, comments, saveContext, fadesWhileScrubbing)
    ViewerEpisodeCenterOverlay(watching, frame, screen, controls, swipe, config, host.onAction, fadesWhileScrubbing)
    ViewerFooterButtons(frame, screen, rotationOffer, host.onAction)
    ViewerTopBarOverlay(watching, frame, screen, controls, episodeStream, config, trail, host.onAction, fadesWhileScrubbing)
    ViewerRelatedStripOverlay(frame, screen, controls, swipe, pendingPostId, relatedShelf, fadesWhileScrubbing)
    ViewerSaveFanOverlay(screen.saveFan)
    if (watching && !frame.inPictureInPicture) {
        ViewerEpisodeSheets(
            streams = selection.media?.streams.orEmpty(),
            currentStream = episodeStream,
            tracks = screen.activeTracks.tracks,
            subtitleTuning = subtitleTuning,
            playbackRate = closestViewerPlaybackRate(frame.uiState.controls.playback.playbackRate),
            openPanel = frame.uiState.controls.panel,
            onDismiss = { panel -> controls.setPanelOpen(panel, false) },
            onAction = host.onAction,
        )
        if (frame.uiState.controls.panel == ViewerPanel.SUBTITLE_TUNING) {
            ViewerSubtitleTuningPanel(
                tuning = subtitleTuning,
                onSize = host.onSubtitleSizeAdjusted,
                onDelay = { host.onAction(ViewerAction.AdjustSubtitleDelay(it)) },
                onDismiss = { controls.setPanelOpen(ViewerPanel.SUBTITLE_TUNING, false) },
            )
        }
    }
    if (frame.locked) {
        ViewerLockOverlay(
            unlockVisible = screen.showsUnlock(frame),
            onTapScreen = screen::revealUnlock,
            onUnlock = {
                screen.hideUnlock()
                host.onAction(ViewerAction.SetLocked(false))
            },
        )
    }
}

@Composable
private fun BoxScope.ViewerBottomStackOverlay(
    frame: ViewerFrame,
    postPagerState: PagerState,
    controls: ViewerControls,
    pendingPostId: MutableState<PostId?>,
    config: ViewerScreenConfig,
    loadMoreFromStrip: () -> Unit,
    fadesWhileScrubbing: Modifier,
    episodeBar: @Composable () -> Unit,
) {
    ViewerChromeVisibility(frame.chromeStage.value >= VIEWER_CHROME_STAGE_STRIPS && !frame.mediaOverviewVisible, Modifier.align(Alignment.BottomCenter)) {
        ViewerBottomStack(frame, postPagerState, controls, pendingPostId, config, loadMoreFromStrip, fadesWhileScrubbing, episodeBar)
    }
}

@Composable
private fun BoxScope.ViewerDockOverlay(
    watching: Boolean,
    frame: ViewerFrame,
    screen: ViewerScreenState,
    controls: ViewerControls,
    activity: ViewerHostActivity?,
    quality: MutableState<com.theoriacodex.domain.model.VideoQuality>,
    qualityHeight: MutableState<Int?>,
    host: ViewerScreenHost,
    config: ViewerScreenConfig,
    comments: ViewerComments,
    saveContext: ViewerSaveContext,
    fadesWhileScrubbing: Modifier,
) {
    if (watching) return
    val selection = frame.selection
    ViewerChromeVisibility(frame.chromeStage.value >= VIEWER_CHROME_STAGE_TOP_BAR, Modifier.align(Alignment.BottomCenter).then(fadesWhileScrubbing)) {
        val dock = viewerDockActions(
            frame, controls, activity, quality, qualityHeight, selection.post.id in config.likedPostIds, comments.countOf(selection.post), host.onAction,
            series = frame.uiState.series,
        )
        ViewerDock(dock) { ViewerDockSave(frame.uiState.series, selection.post, saveContext, screen, controls, host) }
    }
}

@Composable
private fun BoxScope.ViewerEpisodeCenterOverlay(
    watching: Boolean,
    frame: ViewerFrame,
    screen: ViewerScreenState,
    controls: ViewerControls,
    swipe: ViewerSwipeController,
    config: ViewerScreenConfig,
    onAction: (ViewerAction) -> Unit,
    fadesWhileScrubbing: Modifier,
) {
    if (!watching) return
    val navigation = frame.navigation
    ViewerChromeVisibility(
        visible = frame.chromeStage.value >= VIEWER_CHROME_STAGE_STRIPS && !frame.mediaOverviewVisible,
        modifier = Modifier.align(Alignment.Center).then(fadesWhileScrubbing),
    ) {
        ViewerEpisodeCenterControls(
            isPlaying = frame.uiState.controls.playback.playing,
            hideCenterPlayback = !frame.uiState.playbackAvailable || screen.activeTracks.loading || frame.uiState.mediaError != null,
            onTogglePlayback = { controls.markInteraction(); onAction(ViewerAction.TogglePlayback) },
            onPrevious = previousPostOpener(navigation.currentIndex, frame, swipe, config)?.let { prev -> { controls.markInteraction(); prev() } },
            onNext = nextPostOpener(navigation.currentIndex, frame, swipe, config)?.let { next -> { controls.markInteraction(); next() } },
        )
    }
}

@Composable
private fun BoxScope.ViewerTopBarOverlay(
    watching: Boolean,
    frame: ViewerFrame,
    screen: ViewerScreenState,
    controls: ViewerControls,
    episodeStream: com.theoriacodex.domain.model.MediaStream?,
    config: ViewerScreenConfig,
    trail: ViewerTrail,
    onAction: (ViewerAction) -> Unit,
    fadesWhileScrubbing: Modifier,
) {
    val selection = frame.selection
    ViewerChromeVisibility(frame.chromeStage.value >= VIEWER_CHROME_STAGE_TOP_BAR, Modifier.align(Alignment.TopCenter).then(fadesWhileScrubbing)) {
        val (title, subtitle) = frame.uiState.series.topBarTitles(selection.post)
        val units = screen.mediaPagers[selection.post.id]?.units
            ?: frame.uiState.currentPage?.takeIf { it.post.id == selection.post.id }?.let { config.shownUnits(it, frame.uiState.series, frame.isLandscape) }
        val indexLabel = viewerIndexLabel(selection.mediaIndex, selection.mediaItems.size, units)
        val shownTrail = trail.takeUnless { frame.mediaOverviewVisible }
        ViewerChrome(
            source = title,
            subtitle = subtitle,
            indexLabel = indexLabel,
            onBack = controls::back,
            title = shownTrail?.takeIf { it.crumbs.size > 1 }?.let { path ->
                { modifier -> ViewerTrailPath(path, title, indexLabel, screen.trailForks, controls::markInteraction, modifier) }
            },
            trailing = {
                if (watching) {
                    ViewerEpisodeTopActions(
                        currentStream = episodeStream,
                        tracks = screen.activeTracks.tracks,
                        moreExpanded = frame.uiState.controls.panel == ViewerPanel.ACTIONS_MENU,
                        onOpenPanel = { panel -> controls.setPanelOpen(panel, true); controls.markInteraction() },
                        onMoreExpandedChange = { expanded -> controls.setActionsMenuExpanded(expanded); if (expanded) controls.markInteraction() },
                        onStartOver = { restartViewerEpisode(selection.post, controls, onAction) },
                        onClip = { onAction(ViewerAction.StartClip) },
                    )
                }
                if (shownTrail != null) ViewerTrailSearchButtons(shownTrail, controls::markInteraction)
            },
        ) { ViewerTopBarTrail(frame, trail, config, screen, controls) }
    }
}

@Composable
private fun ViewerTopBarTrail(frame: ViewerFrame, trail: ViewerTrail, config: ViewerScreenConfig, screen: ViewerScreenState, controls: ViewerControls) {
    if (frame.mediaOverviewVisible) return
    ViewerTrailRow(frame.selection.post, frame.posts, trail, config.creatorBrowsing, screen.trailForks, controls::markInteraction) {
        ViewerUpNextChip(frame.uiState.pendingQueue.size) {
            controls.markInteraction()
            controls.setPanelOpen(ViewerPanel.UP_NEXT, true)
        }
    }
}

@Composable
private fun BoxScope.ViewerRelatedStripOverlay(
    frame: ViewerFrame,
    screen: ViewerScreenState,
    controls: ViewerControls,
    swipe: ViewerSwipeController,
    pendingPostId: MutableState<PostId?>,
    relatedShelf: ViewerRelatedShelf,
    fadesWhileScrubbing: Modifier,
) {
    val selection = frame.selection
    ViewerChromeVisibility(frame.chromeStage.value >= VIEWER_CHROME_STAGE_STRIPS && !frame.mediaOverviewVisible, Modifier.align(Alignment.TopEnd).padding(top = 112.dp).then(fadesWhileScrubbing)) {
        ViewerRelatedStrip(
            state = relatedShelf.state, posts = relatedShelf.posts, currentPostId = selection.post.id,
            onSelect = { post ->
                controls.markInteraction()
                if (post.id != selection.post.id) {
                    pendingPostId.value = post.id
                    relatedShelf.onInclude()
                }
            },
            onDismiss = { relatedShelf.onDismiss(); controls.markInteraction() },
            onRetry = { relatedShelf.onRetry(); controls.markInteraction() },
            enabled = !swipe.settling && !swipe.dragging,
            onExpandedChange = { screen.relatedStripExpanded = it },
            onInteraction = { controls.markInteraction() },
        )
    }
}

internal fun ViewerScreenState.showsUnlock(frame: ViewerFrame): Boolean = frame.locked && (unlockPeekVisible || frame.touchExplorationEnabled)

@Composable
internal fun viewerUnlockHeight(): Dp =
    WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + VIEWER_UNLOCK_MARGIN + LocalMinimumInteractiveComponentSize.current

@Composable
private fun BoxScope.ViewerLockOverlay(
    unlockVisible: Boolean,
    onTapScreen: () -> Unit,
    onUnlock: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag(VIEWER_LOCK_OVERLAY_TAG)
            .pointerInput(Unit) { awaitEachGesture { consumeLockedGesture(onTapScreen) } },
    )
    ViewerChromeVisibility(
        visible = unlockVisible,
        modifier = Modifier
            .align(Alignment.BottomStart)
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(VIEWER_UNLOCK_MARGIN),
    ) {
        IconButton(
            onClick = onUnlock,
            modifier = Modifier
                .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                .testTag(VIEWER_UNLOCK_TAG)
                .semantics { liveRegion = LiveRegionMode.Polite },
        ) {
            Icon(
                imageVector = Icons.Default.Lock,
                contentDescription = "Unlock controls",
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

private suspend fun androidx.compose.ui.input.pointer.AwaitPointerEventScope.consumeLockedGesture(onTap: () -> Unit) {
    val slop = viewConfiguration.touchSlop
    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
    down.consume()
    var moved = false
    var multiTouch = false
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        if (event.changes.size > 1) multiTouch = true
        event.changes.forEach { it.consume() }
        val primary = event.changes.firstOrNull { it.id == down.id }
        if (primary != null && hypot(primary.position.x - down.position.x, primary.position.y - down.position.y) > slop) {
            moved = true
        }
        if (event.changes.none { it.pressed }) {
            if (!moved && !multiTouch) onTap()
            return
        }
    }
}

@Composable
private fun ViewerBottomStack(
    frame: ViewerFrame,
    postPagerState: PagerState,
    controls: ViewerControls,
    pendingPostId: MutableState<PostId?>,
    config: ViewerScreenConfig,
    loadMoreFromStrip: () -> Unit,
    fadesWhileScrubbing: Modifier,
    episodeControls: @Composable () -> Unit,
) {
    val selection = frame.selection
    val navigation = frame.navigation
    val mirrored = config.readingModeOf(navigation.pages.getOrNull(navigation.currentIndex), frame.uiState.series).reversed
    val strip = remember(navigation) { navigation.stripPosts(frame.uiState, frame.posts) }
    val selected = frame.posts.getOrNull(postPagerState.currentPage)?.id
    val stripIndex = if (navigation.branchAnchor == null) postPagerState.currentPage.coerceIn(strip.indices) else {
        strip.indexOfFirst { it.id == selected }.takeIf { it >= 0 }
            ?: strip.indexOfFirst { it.id == navigation.stripPostId }.coerceAtLeast(0)
    }
    ViewerBottomChrome(
        timelinePresent = selection.reservesTimeline,
        fadesWhileScrubbing = fadesWhileScrubbing,
        lift = LocalViewerTimelineInset.current + if (selection.reservesTimeline) viewerTimelineFooterHeight() else 0.dp,
        pageBar = {
            if (selection.overviewItems.size > 1) {
                key(selection.post.id) {
                    ViewerPageScrubber(
                        source = selection.post.id.source,
                        items = selection.overviewItems,
                        aspectRatio = viewerAspectRatio(selection.post),
                        pageIndex = selection.mediaIndex,
                        mirrored = mirrored,
                        onPageSelected = { controls.jumpToMedia(selection.post.id, it) },
                        onInteractionActiveChanged = { controls.onTimelineInteractionChanged(it) },
                        pageHidden = controls.showsChapterCard(frame),
                    )
                }
            }
        },
    ) {
        if (frame.uiState.series is ViewerSeries.Watching) {
            episodeControls()
        } else {
            ViewerPostStrip(strip, stripIndex, { index ->
                pendingPostId.value = strip[index].id
            }, Modifier.viewerStripRowPadding(frame.isLandscape).testTag("viewer-post-navigation-strip"),
                onLoadMore = loadMoreFromStrip, onInteraction = { controls.markInteraction() },
                openPages = ViewerStripPages(selection.post.id, selection.overviewItems, selection.mediaIndex, mirrored) {
                    controls.jumpToMedia(selection.post.id, it)
                }, chapters = frame.uiState.series is ViewerSeries.Reading, stripMarks = config.stripMarks)
        }
    }
}

@Composable
private fun BoxScope.ViewerFooterButtons(
    frame: ViewerFrame,
    screen: ViewerScreenState,
    rotationOffer: ViewerRotationOffer?,
    onAction: (ViewerAction) -> Unit,
) {
    val rules = ViewerFooterRules(frame, screen)
    ViewerFooterRotation(frame, rotationOffer, rules)
    ViewerSlideshowControl(frame, screen.channelDeadline, rules.chromeVisible, suppressed = rules.slideshowSuppressed, rules.inStripRow, onAction)
}

private class ViewerFooterRules(frame: ViewerFrame, screen: ViewerScreenState) {
    private val bottomOwned = frame.mediaOverviewVisible || screen.timelineInteractionActive || screen.chromeShownForScrub
    val inStripRow = frame.isLandscape && !frame.watching
    val chromeVisible = frame.chromeVisible && (!inStripRow || frame.chromeStage.value >= VIEWER_CHROME_STAGE_STRIPS)
    val bottomRow = if (frame.watching) VIEWER_EPISODE_CONTROLS_HEIGHT else VIEWER_POST_STRIP_HEIGHT
    val rotationSuppressed = bottomOwned || frame.locked || (frame.watching && frame.chromeVisible)
    val slideshowSuppressed = bottomOwned || frame.inPictureInPicture || frame.watching
    val lockSuppressed = bottomOwned || frame.locked || frame.watching
}

@Composable
private fun BoxScope.ViewerFooterRotation(frame: ViewerFrame, offer: ViewerRotationOffer?, rules: ViewerFooterRules) {
    val inRow = rules.inStripRow
    val slideshowShown = frame.offersSlideshow && !rules.slideshowSuppressed
    ViewerRotationLockButton(
        frame.selection, offer, rules.chromeVisible, rules.lockSuppressed, if (inRow) Alignment.BottomEnd else Alignment.BottomStart,
        slot = if (inRow && slideshowShown) 1 else 0, inStripRow = inRow,
    )
    val lockShown = !inRow && offer != null && rules.chromeVisible && !rules.lockSuppressed
    ViewerRotateButton(
        frame.selection, offer, rules.chromeVisible, rules.rotationSuppressed, slot = if (lockShown) 1 else 0, bottomRowHeight = rules.bottomRow,
        inStripRow = inRow,
    )
}

internal const val VIEWER_LOCK_OVERLAY_TAG = "viewer-lock-overlay"

private fun Modifier.viewerStripRowPadding(landscape: Boolean): Modifier =
    if (landscape) padding(start = VIEWER_STRIP_ROW_BUTTON_SLOT, end = VIEWER_STRIP_ROW_BUTTON_SLOT + VIEWER_STRIP_ROW_BUTTON_WIDTH) else this

@Composable
internal fun rememberViewerScrubFade(screen: ViewerScreenState): Modifier {
    val scrubFade by animateFloatAsState(if (screen.timelineInteractionActive) 0f else 1f, tween(TheoriaMotion.SHORT_MS), label = "Viewer scrub fade")
    return Modifier.graphicsLayer { alpha = if (screen.chromeShownForScrub) 0f else scrubFade }
}

internal fun viewerIndexLabel(mediaIndex: Int, mediaCount: Int, units: ViewerUnits?): String? {
    if (mediaCount <= 1) return null
    val unit = units?.takeIf { it.mediaCount == mediaCount }?.unitOf(mediaIndex)
    val lead = unit?.let(units::leadOf) ?: mediaIndex
    val pages = if (unit != null && units.sizeOf(unit) == 2) "${lead + 1}–${lead + 2}" else "${mediaIndex + 1}"
    return "$pages / $mediaCount"
}

private val VIEWER_UNLOCK_MARGIN = 12.dp
