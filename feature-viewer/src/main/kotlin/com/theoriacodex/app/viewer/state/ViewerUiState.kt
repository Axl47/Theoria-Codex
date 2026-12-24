package com.theoriacodex.app.viewer.state

import com.theoriacodex.app.viewer.EpisodeClipRange

import com.theoriacodex.app.viewer.ViewerSeries
import com.theoriacodex.app.viewer.viewerOverviewAvailable
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId

enum class ViewerMediaKind(
    val seekable: Boolean = false,
    val animated: Boolean = seekable,
) {
    IMAGE,
    VIDEO(seekable = true),
    ANIMATED_WEBP(animated = true),
    GIF(seekable = true),
    ANIMATED_IMAGE(animated = true),
    UGOIRA(seekable = true),
    UNKNOWN,
}

data class ViewerReadThrough(val selected: Int, val last: Int)

data class ViewerMediaState(
    val key: ViewerMediaKey,
    val ref: ImageRef,
    val kind: ViewerMediaKind,
    val displayLocation: String?,
    val loadGeneration: Long = 0L,
    val ready: Boolean = false,
    val showsPreviewFallback: Boolean = false,
    val durationMs: Long? = null,
    val decodedStill: Boolean = false,
    val failure: ViewerMediaError? = null,
    val shape: ViewerPageShape? = null,
    val everFailed: Boolean = false,
) {
    init {
        require(loadGeneration >= 0L) { "Viewer media load generation must not be negative" }
        require(failure == null || !ready) { "Viewer media that failed must not be ready" }
        require(ready || !showsPreviewFallback) { "Viewer media that shows its preview fallback must be ready" }
    }
}

enum class ViewerResolutionStatus(val pending: Boolean = false) {
    NOT_REQUIRED,
    IDLE(pending = true),
    REQUESTED(pending = true),
    RESOLVING(pending = true),
    RESOLVED,
    FAILED,
}

data class ViewerResolutionState(
    val status: ViewerResolutionStatus = ViewerResolutionStatus.NOT_REQUIRED,
    val attempt: Int = 0,
    val message: String? = null,
    val recoverable: Boolean = true,
    val resolvedAtMs: Long? = null,
) {
    init {
        require(attempt >= 0) { "Viewer resolution attempt must not be negative" }
    }
}

data class ViewerPageState(
    val post: Post,
    val media: List<ViewerMediaState>,
    val selectedMediaIndex: Int = 0,
    val resolution: ViewerResolutionState = ViewerResolutionState(),
    val pendingMediaIndex: Int? = null,
    val readThrough: ViewerReadThrough? = null,
) {
    val selectedMedia: ViewerMediaState?
        get() = media.getOrNull(selectedMediaIndex)

    val targetMediaIndex: Int
        get() = pendingMediaIndex ?: selectedMediaIndex
}

val ViewerPageState.readThroughIndex: Int
    get() = readThrough?.takeIf { it.selected == selectedMediaIndex }?.last ?: selectedMediaIndex

internal fun ViewerPageState.hasPendingGalleryMedia(): Boolean {
    if (resolution.status == ViewerResolutionStatus.RESOLVED ||
        resolution.status == ViewerResolutionStatus.NOT_REQUIRED
    ) return false
    return (post.galleryLengthUnknown && post.media.isEmpty() && post.full == null) || (post.mediaCount ?: 0) > media.size
}

internal fun ViewerPageState.hasPendingChapterPages(series: ViewerSeries?): Boolean =
    series is ViewerSeries.Reading && hasPendingGalleryMedia()

internal fun ViewerPageState.loadingChapterPages(series: ViewerSeries?): Boolean =
    resolution.status != ViewerResolutionStatus.FAILED && hasPendingChapterPages(series)

data class ViewerPlaybackControlsState(
    val playing: Boolean = false,
    val playbackRate: Float = 1f,
    val restartRequest: Long = 0L,
    val completed: Boolean = false,
    val pausedByUser: Boolean = false,
) {
    init {
        require(playbackRate > 0f) { "Viewer playback rate must be positive" }
        require(restartRequest >= 0L) { "Viewer restart request must not be negative" }
    }
}

internal val ViewerUiState.loopsPlayback: Boolean
    get() = controls.playbackMode == ViewerPlaybackMode.LOOP && !controls.slideshow && series !is ViewerSeries.Watching

internal typealias ViewerPlaybackMode = com.theoriacodex.domain.model.ViewerPlaybackMode

enum class ViewerPanel(
    val inChrome: Boolean,
) {
    ACTIONS_MENU(inChrome = true),
    PLAYBACK_SETTINGS(inChrome = true),
    INFO(inChrome = false),
    EPISODE_STREAM(inChrome = true),
    EPISODE_SUBTITLES(inChrome = true),
    EPISODE_AUDIO(inChrome = true),
    SUBTITLE_TUNING(inChrome = true),
    UP_NEXT(inChrome = true),
}

data class ViewerControlsState(
    val playbackMode: ViewerPlaybackMode = ViewerPlaybackMode.LOOP,
    val panel: ViewerPanel? = null,
    val playback: ViewerPlaybackControlsState = ViewerPlaybackControlsState(),
    val slideshow: Boolean = false,
    val playNextHeld: Boolean = false,
    val locked: Boolean = false,
    val fillScreen: Boolean = false,
    val episode: ViewerEpisodeChoice = ViewerEpisodeChoice(),
    val clip: ViewerClipState? = null,
)

data class ViewerClipState(val mediaKey: ViewerMediaKey, val range: EpisodeClipRange? = null)

sealed interface ViewerMediaError {
    val mediaKey: ViewerMediaKey?
    val message: String

    data class Recoverable(
        override val mediaKey: ViewerMediaKey,
        override val message: String,
        val retryCount: Int = 0,
    ) : ViewerMediaError

    data class Fatal(
        override val mediaKey: ViewerMediaKey?,
        override val message: String,
    ) : ViewerMediaError
}

data class ViewerRelatedNavigation(val anchor: PostId, val postIds: List<PostId>, val openedOn: PostId = anchor)

data class ViewerRelatedBranch(
    val navigation: ViewerRelatedNavigation? = null,
    val extraPostIds: Set<PostId> = emptySet(),
)

data class ViewerUiState(
    val session: ViewerSessionIdentity? = null,
    val series: ViewerSeries? = null,
    val pages: List<ViewerPageState> = emptyList(),
    val stream: List<PostId> = emptyList(),
    val currentPageIndex: Int = 0,
    val controls: ViewerControlsState = ViewerControlsState(),
    val overviewOpen: Boolean = false,
    val mediaError: ViewerMediaError? = null,
    val related: ViewerRelatedBranch = ViewerRelatedBranch(),
    val visit: Long = 0L,
    val blockers: Set<ViewerBlocker> = emptySet(),
    val channel: ViewerChannel = ViewerChannel(),
    val source: ViewerSourceFacts = ViewerSourceFacts(),
    val queue: ViewerQueueState = ViewerQueueState(),
    val closing: Boolean = false,
) {
    val currentPage: ViewerPageState?
        get() = pages.getOrNull(currentPageIndex)

    val currentMedia: ViewerMediaState?
        get() = currentPage?.selectedMedia

    val playbackAvailable: Boolean
        get() = currentMedia?.kind?.animated == true

    val overviewAvailable: Boolean
        get() = viewerOverviewAvailable(currentPage, series)

    val overviewVisible: Boolean
        get() = overviewOpen && overviewAvailable

    companion object {
        val Empty = ViewerUiState()
    }
}
