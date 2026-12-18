@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import com.theoriacodex.app.diagnostics.MediaDebugRef
import com.theoriacodex.app.diagnostics.MediaKind
import com.theoriacodex.app.diagnostics.noteMediaDemand
import com.theoriacodex.app.diagnostics.noteMediaSource

internal class ViewerVideoState(pending: ViewerRecoveryDecision?, startMs: Long = 0L) {
    var player by mutableStateOf<ExoPlayer?>(null)
    var lease by mutableStateOf<VideoPlayerLease?>(null)
    var view: PlayerView? = null
    var subtitleView: SubtitleView? = null
    var subtitleSizePercent: Int? = null
    var cues: List<Cue> = emptyList()
    var loading by mutableStateOf(true)
    var hasRenderedFirstFrame by mutableStateOf(false)
    var looped by mutableStateOf(false)
    var pending by mutableStateOf(pending)
    var bindings by mutableIntStateOf(0)
    val failed get() = pending == ViewerRecoveryDecision.Fail
    var started: ViewerStartedPlayback? = null
    var duration by mutableLongStateOf(0L)
    var position by mutableLongStateOf(startMs)
    var bufferedPosition by mutableLongStateOf(0L)
    var scrubbing by mutableStateOf(false)
    var actuallyPlaying by mutableStateOf(false)
    var aspectRatio by mutableStateOf<Float?>(null)

    fun setPlaying(playing: Boolean) {
        runCatching {
            player?.playWhenReady = playing
            if (playing && !failed) player?.play() else player?.pause()
        }
    }

    private val ownPlayer get() = player?.takeUnless { it.playsNextEpisode }

    fun updateProgress() {
        val active = ownPlayer ?: return
        runCatching {
            active.duration.takeIf { it > 0L }?.let { duration = it }
            active.videoSize.let { size -> viewerAspectRatio(size.displayWidth, size.height) }
                ?.let { aspectRatio = it }
            if (!scrubbing) position = active.currentPosition.coerceAtLeast(0L)
                .let { if (duration > 0L) it.coerceAtMost(duration) else it }
            bufferedPosition = active.bufferedPosition.coerceAtLeast(0L)
                .let { if (duration > 0L) it.coerceAtMost(duration) else it }
        }
    }

    fun seek(target: Long) {
        position = target
        scrubbing = false
        runCatching { ownPlayer?.seekTo(target) }
    }

    fun progress(): ViewerPlaybackProgress? = started?.progress()

    fun follow(decision: ViewerRecoveryDecision, message: String, events: () -> ViewerRendererEvents) {
        pending = decision
        loading = decision != ViewerRecoveryDecision.Fail
        if (decision == ViewerRecoveryDecision.Fail) events().onError(message)
    }

    fun scrubTo(target: Long) {
        position = target
        runCatching { ownPlayer?.scrubTo(target) }
    }

    fun release(target: Long, previews: ViewerScrubPreviews?) {
        if (leaveScrubbingMode() || previews == null) return seek(target)
        scrubbing = false
        position = runCatching { previews.seekReleased(target) }.getOrDefault(target)
    }

    fun cancelScrub() {
        leaveScrubbingMode()
        scrubbing = false
    }

    private fun leaveScrubbingMode(): Boolean = runCatching { ownPlayer?.endScrub() == true }.getOrDefault(false)

    fun jump(deltaMs: Long) {
        val active = ownPlayer ?: return
        runCatching {
            val total = active.duration.takeIf { it > 0L } ?: duration
            val target = (active.currentPosition + deltaMs).coerceAtLeast(0L)
                .let { if (total > 0L) it.coerceAtMost(total) else it }
            seek(target)
        }
    }
}

internal class ViewerVideoTiming(
    private val demand: ViewerMediaDemand,
    episode: Boolean,
    private val source: String? = null,
    private val debug: () -> MediaDebugRef?,
) {
    private val kind = if (episode) MediaKind.EPISODE else MediaKind.VIDEO

    fun noteAcquired(player: Player, playback: VideoPlaybackRequest) {
        val moment = demand.claim(playback.readsAheadFreely())
        player.noteMediaDemand(moment?.demandedAtMs, moment?.resolvedAtMs, kind, debug = debug)
        source?.let(player::noteMediaSource)
    }
}

internal fun viewerVideoListener(
    player: ExoPlayer,
    state: ViewerVideoState,
    recovery: ViewerVideoRecovery,
    events: () -> ViewerRendererEvents,
): Player.Listener {
    val firstFrame = FirstFrameTraceGate()
    fun owns() = state.player === player && !player.playsNextEpisode
    return object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (!owns()) return
            runCatching {
                state.loading = playbackState == Player.STATE_IDLE || playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_ENDED) events().onPlaybackCompleted()
                state.updateProgress()
            }
        }
        override fun onPlayerError(error: PlaybackException) {
            if (!owns()) return
            com.theoriacodex.domain.diagnostics.Diagnostics.report("playback", "Viewer video error: ${error.errorCodeName}", error)
            if (state.pending != null) return
            val decision = recovery.decide(ViewerRecoveryEvent.PlayerError(error.errorCode, player.currentPosition.coerceAtLeast(0L)))
            state.follow(decision, viewerVideoFailureMessage(error.errorCode, error.message), events)
        }
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (state.player !== player) return
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && player.playsNextEpisode) {
                state.actuallyPlaying = false
                state.setCues(emptyList())
                events().onPlaybackRolledOn()
            }
            if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) return
            state.looped = true
            events().onPlaybackLooped()
        }
        override fun onRenderedFirstFrame() {
            if (!owns()) return
            firstFrame.recordOnce(MediaTraceSections.VIEWER_FIRST_FRAME)
            state.hasRenderedFirstFrame = true
            events().onReady()
        }
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) {
                events().onPlaybackIntentChanged(false)
            }
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM && owns()) {
                events().onPlaybackCompleted()
            }
        }
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!owns()) return
            state.handlePlayingChanged(isPlaying, events)
        }
        override fun onCues(cueGroup: CueGroup) {
            if (!owns()) return
            state.setCues(cueGroup.cues)
        }

    }
}

internal fun ViewerVideoState.setCues(rawCues: List<Cue>) {
    val sanitized = rawCues.map(::sanitizeViewerSubtitleCue)
    cues = sanitized
    subtitleView?.setCues(sanitized)
}

internal fun ViewerVideoState.adopt(player: Player, started: ViewerStartedPlayback, events: () -> ViewerRendererEvents) {
    loading = player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_BUFFERING
    if (!player.isPlaying) return
    if (!player.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) started.onIsPlayingChanged(true)
    handlePlayingChanged(true, events)
}

private fun ViewerVideoState.handlePlayingChanged(isPlaying: Boolean, events: () -> ViewerRendererEvents) {
    actuallyPlaying = isPlaying
    if (isPlaying) {
        loading = false
        events().onReady()
    }
}

internal class ViewerVideoStart(
    private val resume: () -> Long,
    private val settledStart: (positionMs: Long, durationMs: Long) -> Long?,
) {
    var underWay = false
        private set

    fun startMs(): Long = resume().coerceAtLeast(0L)

    fun applyTo(player: Player): ViewerStartedPlayback {
        val settledStart = settledStart.takeUnless { underWay } ?: { _, _ -> null }
        return ViewerStartedPlayback(player, startMs(), settledStart) { underWay = true }.also(player::addListener)
    }
}

internal class ViewerStartedPlayback(
    private val player: Player,
    private val resumeMs: Long,
    private val settledStart: (positionMs: Long, durationMs: Long) -> Long?,
    private val arrived: () -> Unit = {},
) : Player.Listener {
    private var settled = resumeMs == 0L
    private var shown = false
    private val itemEnd = ViewerItemEnd()
    private var rolledOn = false
    private var rolledDurationMs = C.TIME_UNSET
    var atPosition = false
        private set

    init {
        if (!settled) {
            if (player.currentPosition != resumeMs) player.seekTo(resumeMs)
            settle()
        }
    }

    private fun settle() {
        val durationMs = player.duration.takeIf { it > 0L } ?: return
        settledStart(resumeMs, durationMs)?.takeIf { it != resumeMs }?.let { target ->
            player.seekTo(target)
            shown = false
        }
        settled = true
        arrive()
    }

    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
        if (!settled) settle()
    }

    override fun onRenderedFirstFrame() {
        shown = true
        arrive()
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (!isPlaying) return
        shown = true
        arrive()
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = itemEnd.onPlayWhenReadyChanged(playWhenReady, reason)

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        itemEnd.onPositionDiscontinuity(oldPosition, newPosition, reason)
        if (reason != Player.DISCONTINUITY_REASON_AUTO_TRANSITION || oldPosition.mediaItemIndex == newPosition.mediaItemIndex || rolledOn) return
        rolledOn = true
        rolledDurationMs = player.currentTimeline.takeIf { oldPosition.mediaItemIndex < it.windowCount }
            ?.getWindow(oldPosition.mediaItemIndex, Timeline.Window())?.durationMs ?: C.TIME_UNSET
    }

    private fun arrive() {
        if (atPosition || !settled || !shown) return
        atPosition = true
        arrived()
    }

    fun progress(positionMs: Long = player.currentPosition): ViewerPlaybackProgress? {
        if (!atPosition) return null
        if (!rolledOn) return viewerPlaybackProgress(positionMs, player.duration)
        return rolledDurationMs.takeIf { it > 0L }?.let { viewerPlaybackProgress(it, it) }
    }

    fun releaseProgress(): ViewerPlaybackProgress? =
        if (rolledOn) progress() else progress(if (ended) player.duration else player.currentPosition)

    fun resumeMs(): Long? {
        if (!atPosition) return null
        return if (rolledOn || ended) 0L else player.currentPosition.coerceAtLeast(0L)
    }

    private val ended get() = player.playbackState == Player.STATE_ENDED || itemEnd.ended
}

internal class ViewerSeekReports(
    private val started: ViewerStartedPlayback,
    private val scrubbing: () -> Boolean,
    private val report: (ViewerPlaybackProgress) -> Unit,
) : Player.Listener {
    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        if (reason != Player.DISCONTINUITY_REASON_SEEK || scrubbing()) return
        started.progress(newPosition.positionMs)?.let(report)
    }
}

private fun viewerPlaybackProgress(positionMs: Long, durationMs: Long): ViewerPlaybackProgress? =
    durationMs.takeIf { it > 0L }?.let { ViewerPlaybackProgress(positionMs.coerceIn(0L, it), it) }
