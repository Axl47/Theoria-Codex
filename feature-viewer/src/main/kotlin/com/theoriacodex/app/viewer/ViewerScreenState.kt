package com.theoriacodex.app.viewer

import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.theoriacodex.app.viewer.state.ViewerChannel
import com.theoriacodex.app.viewer.state.ViewerSourceFacts
import com.theoriacodex.app.viewer.state.ViewerDeadline
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerMediaKind
import com.theoriacodex.app.viewer.state.ViewerMediaState
import com.theoriacodex.app.viewer.state.ViewerPageState
import com.theoriacodex.app.viewer.state.ViewerPanel
import com.theoriacodex.app.viewer.state.ViewerUiState
import com.theoriacodex.app.viewer.state.repeatsVideo
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId

internal enum class InfoSheetTarget { Top, Comments }

@Stable
internal class ViewerScreenState(val activityClock: ViewerActivityClock = ViewerActivityClock()) {
    val imageSession = ViewerImageSession()
    val activeTracks = ViewerActiveTracks()
    val streamAttempts = ViewerStreamAttempts()
    val mediaPagers = mutableMapOf<PostId, PagerState>()
    var chapterCard by mutableStateOf<ViewerChapterCardSpot?>(null)
    val verticalGalleries = mutableStateMapOf<PostId, ViewerVerticalGalleryState>()
    val verticalGalleryPositions = mutableMapOf<PostId, ViewerVerticalGalleryState>()
    val pendingMediaJumpByPost = mutableStateMapOf<PostId, Int>()
    var touching by mutableStateOf(false)
    var channelDeadline by mutableStateOf<ViewerDeadline?>(null)
    val playingVideos = ViewerPlayingVideos()
    var timelineInteractionActive by mutableStateOf(false)
    var chromeShownForScrub by mutableStateOf(false)
    var relatedStripExpanded by mutableStateOf(false)
    var heldBack = false
    var dismissAsked = false

    val saveFan = ViewerSaveFanState()

    val trailForks = ViewerTrailForks()

    var infoSheetTarget by mutableStateOf(InfoSheetTarget.Top)

    var unlockPeekVisible by mutableStateOf(false)
    var unlockPeekSerial by mutableIntStateOf(0)

    fun revealUnlock() {
        unlockPeekVisible = true
        unlockPeekSerial += 1
    }

    fun hideUnlock() {
        unlockPeekVisible = false
    }
}

internal fun restartViewerEpisode(post: Post, controls: ViewerControls, onAction: (ViewerAction) -> Unit) {
    controls.jumpToMedia(post.id, 0)
    onAction(ViewerAction.RestartPlayback)
    controls.setPanelOpen(ViewerPanel.INFO, false)
    controls.setPanelOpen(ViewerPanel.ACTIONS_MENU, false)
}

internal class ViewerControls(
    private val onAction: (ViewerAction) -> Unit,
    private val screen: ViewerScreenState,
    private val overviewVisible: Boolean,
    private val chromeVisible: State<Boolean>,
    private val opening: Boolean,
    private val returning: Boolean,
    private val closing: State<Boolean>,
) {
    fun setInfoSheetVisible(visible: Boolean) = setPanelOpen(ViewerPanel.INFO, visible)

    fun openInfoSheetAtComments() {
        screen.infoSheetTarget = InfoSheetTarget.Comments
        setInfoSheetVisible(true)
    }

    val infoSheetTarget: InfoSheetTarget get() = screen.infoSheetTarget

    val trailForks: ViewerTrailForks get() = screen.trailForks

    fun resetInfoSheetTarget() {
        screen.infoSheetTarget = InfoSheetTarget.Top
    }

    fun setPlaybackEnabled(enabled: Boolean) {
        onAction(if (enabled) ViewerAction.Play else ViewerAction.Pause)
    }

    fun setActionsMenuExpanded(expanded: Boolean) = setPanelOpen(ViewerPanel.ACTIONS_MENU, expanded)

    fun cancelClip() = onAction(ViewerAction.CancelClip)

    fun setPlaybackSettingsExpanded(expanded: Boolean) = setPanelOpen(ViewerPanel.PLAYBACK_SETTINGS, expanded)

    fun setPanelOpen(panel: ViewerPanel, open: Boolean) {
        onAction(if (open) ViewerAction.ShowPanel(panel) else ViewerAction.HidePanel(panel))
    }

    fun setOverviewVisible(visible: Boolean) {
        if (visible != overviewVisible) onAction(ViewerAction.ToggleOverview)
    }

    fun stopSlideshow() {
        onAction(ViewerAction.SetSlideshow(false))
    }

    fun markInteraction() {
        screen.activityClock.tick()
        if (!chromeVisible.value && !opening && !returning) onAction(ViewerAction.ToggleChrome)
    }

    fun markPassiveInteraction() = screen.activityClock.tick()

    fun beginScrub() {
        screen.chromeShownForScrub = !chromeVisible.value && !opening && !returning
        markInteraction()
    }

    fun endScrub() {
        if (screen.chromeShownForScrub) onAction(ViewerAction.SetChromeVisible(false))
        screen.chromeShownForScrub = false
    }

    fun toggleChrome() {
        onAction(ViewerAction.ToggleChrome)
        screen.activityClock.tick()
    }

    fun showsChapterCard(frame: ViewerFrame): Boolean = screen.showsChapterCard(frame)

    fun jumpToMedia(postId: PostId, mediaIndex: Int) {
        onAction(ViewerAction.SelectMedia(mediaIndex))
        screen.chapterCard = null
        screen.pendingMediaJumpByPost[postId] = mediaIndex
        markInteraction()
    }

    fun onTimelineInteractionChanged(isActive: Boolean) {
        screen.timelineInteractionActive = isActive
        if (!isActive) return
        stopSlideshow()
        markInteraction()
    }

    fun back() {
        if (!overviewVisible) return requestDismiss()
        setOverviewVisible(false)
        markInteraction()
    }

    val dismissing: Boolean get() = closing.value || screen.dismissAsked

    fun requestDismiss() {
        if (dismissing) return
        screen.dismissAsked = true
        onAction(ViewerAction.PrepareDismiss)
    }
}

@Composable
internal fun rememberViewerControls(
    onAction: (ViewerAction) -> Unit,
    screen: ViewerScreenState,
    overviewVisible: Boolean,
    chromeVisible: State<Boolean>,
    opening: Boolean,
    returning: Boolean,
    closing: State<Boolean>,
): ViewerControls = remember(onAction, screen, overviewVisible, chromeVisible, opening, returning, closing) {
    ViewerControls(onAction, screen, overviewVisible, chromeVisible, opening, returning, closing)
}

internal class ViewerSelection(
    val post: Post,
    val mediaItems: List<ImageRef>,
    val mediaIndex: Int,
    val canPlayUgoira: Boolean,
    val overviewItems: List<ViewerMediaOverviewItem>,
    private val imageSession: ViewerImageSession = ViewerImageSession(),
) {
    val media: ImageRef? = mediaItems.getOrNull(mediaIndex)
    private val kind = media?.let { viewerRendererMediaKind(post, it, canPlayUgoira) }
    val isSeekable = kind?.seekable == true
    val canDownload = kind == ViewerMediaKind.UGOIRA || !media?.url.isNullOrBlank()
    val reservesTimeline get() = kind != null && media != null && imageSession.isAnimated(kind, media)
}

@Composable
internal fun rememberViewerSelection(
    uiState: ViewerUiState,
    page: ViewerPageState,
    canPlayUgoira: Boolean,
    imageSession: ViewerImageSession,
): ViewerSelection {
    val post = page.post
    val mediaItems = remember(post) { page.media.map(ViewerMediaState::ref) }
    val mediaIndex = uiState.currentPage?.selectedMediaIndex?.coerceIn(0, mediaItems.lastIndex) ?: 0
    val overviewItems = remember(post) { viewerMediaOverviewItems(page) }
    return remember(post, mediaItems, mediaIndex, canPlayUgoira, overviewItems, imageSession) {
        ViewerSelection(post, mediaItems, mediaIndex, canPlayUgoira, overviewItems, imageSession)
    }
}

@Composable
internal fun rememberViewerFrame(
    uiState: ViewerUiState,
    navigation: ViewerPostNavigation,
    posts: List<Post>,
    selection: ViewerSelection,
    chromeVisible: State<Boolean>,
    chromeStage: State<Int>,
    opening: Boolean,
    returning: Boolean,
    inPictureInPicture: Boolean,
    touchExplorationEnabled: Boolean,
    isLandscape: Boolean,
): ViewerFrame {
    val requested = uiState.ignoringTransientControls()
    return remember(requested, navigation, posts, selection, chromeVisible, chromeStage, opening, returning, inPictureInPicture, touchExplorationEnabled, isLandscape) {
        ViewerFrame(requested, navigation, posts, selection, chromeVisible, chromeStage, opening, returning, inPictureInPicture, touchExplorationEnabled, isLandscape)
    }
}

private fun ViewerUiState.ignoringTransientControls(): ViewerUiState =
    if (visit == 0L && blockers.isEmpty() && channel == ViewerChannel() && source == ViewerSourceFacts()) this else
        copy(visit = 0L, blockers = emptySet(), channel = ViewerChannel(), source = ViewerSourceFacts())

internal class ViewerFrame(
    val uiState: ViewerUiState,
    val navigation: ViewerPostNavigation,
    val posts: List<Post>,
    val selection: ViewerSelection,
    private val chromeVisibleState: State<Boolean>,
    val chromeStage: State<Int>,
    val opening: Boolean,
    val returning: Boolean,
    val inPictureInPicture: Boolean,
    val touchExplorationEnabled: Boolean,
    val isLandscape: Boolean,
) {
    val chromeVisible: Boolean get() = chromeVisibleState.value

    val closing = uiState.closing

    val leaving = closing || returning

    val videoRepeats: Boolean = uiState.repeatsVideo

    val mediaOverviewVisible = uiState.overview.visible && !inPictureInPicture

    val watching = uiState.series is ViewerSeries.Watching

    val locked = uiState.controls.locked && watching && !inPictureInPicture

    val clipping = uiState.controls.clip != null && watching && !inPictureInPicture

    val reading = uiState.series is ViewerSeries.Reading

    val mediaEdgeToEdge = isLandscape || inPictureInPicture || reading

    val systemControlsReady = !opening && uiState.session != null
}
