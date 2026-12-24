@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.graphics.Bitmap
import android.view.PixelCopy
import android.view.Surface
import android.view.TextureView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.setValue
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.IntState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.theoriacodex.domain.model.SubtitleTuning
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import kotlinx.coroutines.delay
import androidx.compose.runtime.snapshotFlow
import com.theoriacodex.app.ui.motion.TheoriaMotion
import com.theoriacodex.app.media.isMediaNetworkMetered
import com.theoriacodex.app.media.rememberMediaNetworkMetered
import com.theoriacodex.app.diagnostics.MediaDebugRef
import com.theoriacodex.app.diagnostics.mediaDebugRef
import kotlin.math.roundToInt

@Composable
internal fun ViewerVideoPlayer(
    media: ImageRef,
    quality: com.theoriacodex.domain.model.VideoQuality,
    qualityHeight: Int?,
    streamLabel: String?,
    postId: PostId,
    sourceKey: SourceKey,
    demand: ViewerMediaDemand,
    playbackDiagnosticsEnabled: Boolean,
    modifier: Modifier = Modifier,
    terminalMessage: String? = null,
    mediaModifier: Modifier = Modifier,
    aspectRatio: Float? = null,
    controls: ViewerRendererControls,
    events: ViewerRendererEvents,
    mediaKey: ViewerMediaKey,
    positions: ViewerVideoPositions,
    loadingPreview: (@Composable () -> Unit)? = null,
    episode: ViewerEpisodeStreams? = null,
    subtitleTuning: SubtitleTuning = SubtitleTuning(),
) {
    val context = LocalContext.current
    val metered by rememberMediaNetworkMetered()
    val playback = rememberViewerPlayback(media, sourceKey, quality, qualityHeight, streamLabel, metered, playing = controls.isActive)
    if (!terminalMessage.isNullOrBlank()) {
        ViewerVideoMessage(terminalMessage, modifier)
        return
    }
    if (playback == null) {
        LaunchedEffect(media, controls.loadGeneration) { events.onError("Video unavailable") }
        ViewerVideoMessage("Video unavailable", modifier)
        return
    }
    val startMs = positions.position(mediaKey)
    val resumeFrame = positions.resumeFrame(mediaKey).takeIf { startMs > 0L }
    if (!controls.isActive && !(controls.isPreloading && playback.readsAheadFreely())) {
        Box(modifier.background(Color.Black).testTag(viewerVideoTestTag(postId))) {
            ViewerVideoPlaceholder(loadingPreview.takeIf { startMs == 0L }, resumeFrame, controls.fillScreen, Modifier.matchParentSize())
        }
        return
    }
    val key = ViewerVideoKey.of(ViewerMediaLoad(mediaKey, controls.loadGeneration), media, streamLabel, episode?.linksResolvedAtMs, playback)
    val latestEpisode = rememberUpdatedState(episode)
    val recovery = remember(key) { ViewerVideoRecovery(key.load, episode, key.label, current = { latestEpisode.value }) }
    val state = remember(key) { ViewerVideoState(recovery.opening(startMs), startMs) }
    val start = remember(mediaKey, positions) { ViewerVideoStart({ positions.position(mediaKey) }) { at, duration -> positions.settledStart(mediaKey, at, duration) } }
    val clipReturn = remember(mediaKey) { ViewerClipReturnPosition() }
    val poster = loadingPreview.takeIf { startMs == 0L && !start.underWay }
    val carried = remember(state) { positions.takeCarried(mediaKey)?.also { state.loading = false } }
    val cover = carried.takeUnless { state.loading } ?: resumeFrame.takeIf { !start.underWay }
    val timing = remember(demand, sourceKey, postId, episode != null) {
        ViewerVideoTiming(demand, episode = episode != null, source = sourceKey.id, debug = mediaDebugRef { MediaDebugRef(sourceKey.id, postId.sourcePostId) })
    }
    val next = episode?.next
    if (state.pending != ViewerRecoveryDecision.AskForFreshLinks || state.player != null) ViewerVideoBinding(state, playback, controls, subtitleTuning.delayMs, events.carryingPicture(state, positions, next?.key), recovery, start, timing) { releasedMs, progress ->
        val resumeMs = clipReturn.ms ?: releasedMs
        context.videoPlaybackInfrastructure().feedPositionHandoff.publish(mediaKey, positions.save(mediaKey, resumeMs))
        progress?.let { events.onPlaybackProgress?.invoke(it) }
    }
    ViewerVideoStreamRecovery(state, recovery, episode, events)
    val nextPlayback = remember(next?.key, next?.media, next?.streamLabel, sourceKey, quality, qualityHeight) {
        next?.let { it.media.viewerPlayback(sourceKey, quality, context.isMediaNetworkMetered(), qualityHeight, it.streamLabel) }
    }
    ViewerQueuedEpisode(state, nextPlayback.takeIf { controls.isActive && !controls.repeatsAtEnd && next?.let { positions.position(it.key) } == 0L }, next?.rollsOn == true)
    ReportViewerPlaybackProgress(state, events.onPlaybackProgress)
    CountViewerPlayingVideo(state.actuallyPlaying, looping = controls.loopPlayback && state.looped)
    FollowViewerActiveTracks(state.player, controls.isActive, loading = state.loading && !state.failed)
    ViewerVideoSystemBindings(state, controls.isActive && controls.systemControlsReady, controls.fillScreen, events)
    ReportViewerVideoShape(state.player, controls.isActive, mediaKey)
    ViewerVideoCommands(state, controls, clipReturn)
    ViewerVideoSubtitleDelay(state, subtitleTuning.delayMs, playing = controls.isActive && controls.isPlaying && state.actuallyPlaying)
    ViewerVideoLifecycle(state, controls)
    ViewerVideoProgress(state, events)
    TrackViewerLivePosition(state, positions, mediaKey, controls.isActive)
    ViewerResumeFrames(state, positions, mediaKey, controls.isActive)
    ViewerVideoContent(state, postId, playback, playbackDiagnosticsEnabled, controls, events, modifier, mediaModifier, aspectRatio, poster, cover, subtitleTuning.sizePercent)
}

@Composable
private fun ViewerResumeFrames(state: ViewerVideoState, positions: ViewerVideoPositions, mediaKey: ViewerMediaKey, active: Boolean) {
    DisposableEffect(state, positions, mediaKey, active) {
        val offer = if (active) positions.offerLeavingFrame(mediaKey, state::captureResumeFrame) else null
        onDispose { offer?.close() }
    }
}

internal fun ViewerVideoState.captureResumeFrame(deliver: (ViewerResumeFrame) -> Unit) {
    val shown = player?.takeIf {
        !it.playsNextEpisode && hasRenderedFirstFrame && started?.atPosition == true && it.playbackState == Player.STATE_READY && it.currentPosition > 0L
    } ?: return
    val texture = shownTexture() ?: return
    val surfaceTexture = texture.surfaceTexture ?: return
    val positionMs = shown.currentPosition
    val durationMs = shown.duration
    val source = runCatching { Surface(surfaceTexture) }.getOrNull() ?: return
    runCatching {
        val bitmap = texture.emptyPicture()
        val request = PixelCopy.Request.Builder.ofSurface(source).setDestinationBitmap(bitmap).build()
        PixelCopy.request(request, texture.context.mainExecutor) { result ->
            source.release()
            if (result.status == PixelCopy.SUCCESS) deliver(ViewerResumeFrame(positionMs, durationMs, result.bitmap.apply { prepareToDraw() }.asImageBitmap()))
        }
    }.onFailure { source.release() }
}

private fun ViewerRendererEvents.carryingPicture(state: ViewerVideoState, positions: ViewerVideoPositions, next: ViewerMediaKey?) = copy(
    onPlaybackRolledOn = {
        next?.let { positions.carryInto(it, state.shownPicture()) }
        onPlaybackRolledOn()
    },
)

private fun ViewerVideoState.shownPicture(): ImageBitmap? {
    if (!hasRenderedFirstFrame) return null
    return shownTexture()?.let { it.getBitmap(it.emptyPicture()) }?.asImageBitmap()
}

private fun ViewerVideoState.shownTexture(): TextureView? =
    (view?.videoSurfaceView as? TextureView)?.takeIf { it.isAvailable && it.width > 0 && it.height > 0 }

private fun TextureView.emptyPicture(): Bitmap {
    val scale = minOf(1f, VIEWER_RESUME_FRAME_EDGE_PX / maxOf(width, height))
    return Bitmap.createBitmap((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
}

@Composable
private fun ViewerVideoBinding(
    state: ViewerVideoState,
    playback: VideoPlaybackRequest,
    controls: ViewerRendererControls,
    subtitleDelayMs: Long,
    events: ViewerRendererEvents,
    recovery: ViewerVideoRecovery,
    start: ViewerVideoStart,
    timing: ViewerVideoTiming,
    onRelease: (resumeMs: Long, progress: ViewerPlaybackProgress?) -> Unit,
) {
    val context = LocalContext.current
    val latestEvents by rememberUpdatedState(events)
    val latestOnRelease by rememberUpdatedState(onRelease)
    val activeTracks = LocalViewerActiveTracks.current
    DisposableEffect(state, playback, state.bindings) {
        val pool = context.videoPlaybackInfrastructure().viewerVideoPlayerPool
        val lease = pool.acquire(playback, loop = controls.repeatsAtEnd, startMs = start.startMs())
        val player = lease.player
        activeTracks?.chooseIn(player)
        timing.noteAcquired(player, playback)
        val started = start.applyTo(player)
        player.playbackParameters = PlaybackParameters(controls.playbackRate)
        player.setSubtitleDelay(subtitleDelayMs)
        val listener = viewerVideoListener(player, state, recovery) { latestEvents }
        val seeks = ViewerSeekReports(started, { state.scrubbing }) { progress -> latestEvents.onPlaybackProgress?.invoke(progress) }
        player.addListener(listener)
        player.addListener(seeks)
        state.started = started
        state.lease = lease
        state.player = player
        state.updateProgress()
        state.setCues(player.currentCues.cues)
        state.setPlaying(controls.isActive && controls.isPlaying)
        state.adopt(player, started) { latestEvents }
        onDispose {
            started.resumeMs()?.let { latestOnRelease(it, started.releaseProgress()) }
            val handedOn = player.playsNextEpisode
            player.removeListener(started)
            player.removeListener(seeks)
            player.removeListener(listener)
            state.actuallyPlaying = false
            if (!handedOn) state.setPlaying(false)
            state.setCues(emptyList())
            if (state.player === player) {
                state.player = null
                state.started = null
                state.lease = null
            }
            runCatching { state.view?.player = null }
            pool.recycle(lease)
            state.view = null
            state.subtitleView = null
        }
    }
}

@Composable
private fun ViewerVideoSystemBindings(state: ViewerVideoState, active: Boolean, fillScreen: Boolean, events: ViewerRendererEvents) {
    val player = state.player
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val latestEvents by rememberUpdatedState(events)
    DisposableEffect(player, active, owner) {
        val binding = if (active && player != null) attachViewerMediaSession(owner.lifecycle) {
            val session = createViewerMediaSession(context, player) { latestEvents.onPlaybackIntentChanged(it) }
            java.io.Closeable { session.release() }
        } else null
        onDispose { binding?.close() }
    }
    DisposableEffect(player, active, fillScreen) {
        val pictureInPicture = if (active && player != null) {
            context.viewerActivity()?.viewerAutoPictureInPicture?.bind(player) { state.view.takeUnless { fillScreen } }
        } else null
        onDispose { pictureInPicture?.close() }
    }
}

@Composable
private fun ViewerVideoStreamRecovery(state: ViewerVideoState, recovery: ViewerVideoRecovery, episode: ViewerEpisodeStreams?, events: ViewerRendererEvents) {
    LaunchedEffect(state.hasRenderedFirstFrame) { if (state.hasRenderedFirstFrame) recovery.onPlayed() }
    LaunchedEffect(state) { snapshotFlow { state.position }.collect(recovery::onProgress) }
    val latestEpisode by rememberUpdatedState(episode)
    val latestEvents by rememberUpdatedState(events)
    LaunchedEffect(state, state.pending) {
        when (val pending = state.pending) {
            ViewerRecoveryDecision.RetryInPlace -> {
                delay(VIDEO_DECODER_RETRY_DELAY_MS)
                state.pending = null
                state.bindings += 1
            }
            ViewerRecoveryDecision.AskForFreshLinks -> {
                var outcome: ViewerMediaRecovery? = null
                try {
                    outcome = latestEpisode?.ask?.invoke() ?: ViewerMediaRecovery.NOTHING_NEW
                } finally {
                    if (outcome == null) recovery.onAskCancelled()
                }
                if (outcome == ViewerMediaRecovery.NOTHING_NEW) {
                    state.follow(recovery.decide(ViewerRecoveryEvent.NothingNew), VIEWER_VIDEO_FAILED) { latestEvents }
                }
            }
            is ViewerRecoveryDecision.FallBack -> latestEpisode?.fallBack?.invoke(pending.label)
            ViewerRecoveryDecision.Fail, null -> Unit
        }
    }
}

@Composable
private fun ReportViewerPlaybackProgress(state: ViewerVideoState, report: ((ViewerPlaybackProgress) -> Unit)?) {
    if (report == null) return
    val latestReport by rememberUpdatedState(report)
    LaunchedEffect(state) {
        reportPlaybackProgress(snapshotFlow { state.actuallyPlaying }, state::progress) { latestReport(it) }
    }
}

@Composable
private fun ViewerVideoCommands(state: ViewerVideoState, controls: ViewerRendererControls, clipReturn: ViewerClipReturnPosition) {
    var handledRestart by remember(state) { mutableLongStateOf(controls.restartRequest) }
    LaunchedEffect(state.player, controls.repeatsAtEnd) {
        state.player?.repeatMode = if (controls.repeatsAtEnd) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }
    LaunchedEffect(state.player, controls.playbackRate) {
        runCatching { state.player?.playbackParameters = PlaybackParameters(controls.playbackRate) }
    }
    LaunchedEffect(state.player, controls.restartRequest) {
        if (controls.restartRequest != handledRestart) {
            handledRestart = controls.restartRequest
            state.seek(0L)
            state.setPlaying(controls.isActive && controls.isPlaying)
        }
    }
    ViewerClipReturn(state, controls.clipping, clipReturn)
    ViewerSeekJumps(controls.seekJumpSerial, controls.seekJumpDeltaMs, { controls.isActive && !state.failed && !state.scrubbing }, state::jump)
}

@Composable
private fun ViewerVideoLifecycle(state: ViewerVideoState, controls: ViewerRendererControls) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, state.player, controls.isActive, controls.isPlaying, state.failed) {
        state.setPlaying(controls.isActive && controls.isPlaying && !state.failed && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME -> state.setPlaying(controls.isActive && controls.isPlaying && !state.failed)
                Lifecycle.Event.ON_PAUSE -> if (context.viewerActivity()?.keepViewerPlayingOnPause != true) state.setPlaying(false)
                Lifecycle.Event.ON_STOP -> state.setPlaying(false)
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
}

@Composable
private fun ViewerVideoProgress(state: ViewerVideoState, events: ViewerRendererEvents) {
    LaunchedEffect(state, state.duration) { if (state.duration > 0L) events.onDurationKnown(state.duration) }
    LaunchedEffect(state, state.player, state.failed, state.scrubbing) {
        if (state.failed) return@LaunchedEffect
        while (true) {
            delay(120L)
            state.updateProgress()
        }
    }
}

@Composable
private fun TrackViewerLivePosition(state: ViewerVideoState, positions: ViewerVideoPositions, mediaKey: ViewerMediaKey, active: Boolean) {
    LaunchedEffect(state, positions, mediaKey, active) {
        if (active) snapshotFlow { state.position }.collect { positionMs -> positions.noteLive(mediaKey, positionMs) }
    }
}

@Composable
private fun ViewerVideoContent(
    state: ViewerVideoState,
    postId: PostId,
    playback: VideoPlaybackRequest,
    diagnosticsEnabled: Boolean,
    controls: ViewerRendererControls,
    events: ViewerRendererEvents,
    modifier: Modifier,
    mediaModifier: Modifier,
    aspectRatio: Float?,
    loadingPreview: (@Composable () -> Unit)?,
    resumeFrame: ImageBitmap?,
    subtitleSizePercent: Int,
) {
    val diagnostics = playbackDiagnosticsSemantics(diagnosticsEnabled, state.actuallyPlaying, "Viewer")
    val parentHeightPx = remember { mutableIntStateOf(0) }
    val viewBottomPx = remember { mutableFloatStateOf(0f) }
    val effectiveAspectRatio = if (controls.fillScreen) null else state.aspectRatio ?: aspectRatio
    val videoModifier = if (controls.fillScreen) Modifier.fillMaxSize() else Modifier.viewerFittedMedia(effectiveAspectRatio)
    Box(
        modifier
            .onSizeChanged { parentHeightPx.intValue = it.height }
            .testTag(viewerVideoTestTag(postId))
            .then(diagnostics?.let {
                Modifier.semantics { stateDescription = it.stateDescription; contentDescription = it.contentDescription }
            } ?: Modifier),
        contentAlignment = Alignment.Center,
    ) {
        ViewerVideoSurface(
            state = state,
            postId = postId,
            diagnosticsEnabled = diagnosticsEnabled,
            fillScreen = controls.fillScreen,
            subtitleSizePercent = subtitleSizePercent,
            parentHeightPx = parentHeightPx,
            viewBottomPx = viewBottomPx,
            modifier = videoModifier
                .onPlaced { coordinates -> viewBottomPx.floatValue = coordinates.positionInParent().y + coordinates.size.height }
                .then(mediaModifier),
        )
        if (!state.hasRenderedFirstFrame && !state.failed) ViewerVideoPlaceholder(loadingPreview, resumeFrame, controls.fillScreen, Modifier.matchParentSize().hidingUnshapedVideo(aspectRatio))
        val holdScrub = LocalViewerHoldScrub.current
        val holdScrubbing by remember(holdScrub) { derivedStateOf { holdScrub?.phase is ViewerHoldScrubPhase.Dragging } }
        ViewerChromeVisibility(controls.showControls && controls.dimBackdrop && !state.scrubbing && !holdScrubbing, Modifier.matchParentSize()) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = VIEWER_DIM_BACKDROP_ALPHA)))
        }
        if (state.loading && !state.failed) CircularProgressIndicator()
        if (state.failed) Text(VIEWER_VIDEO_FAILED, color = MaterialTheme.colorScheme.onBackground)
        ViewerVideoTimelineOverlay(state, playback, controls, events, effectiveAspectRatio, Modifier.align(Alignment.BottomCenter))
    }
}

private fun Modifier.hidingUnshapedVideo(aspectRatio: Float?): Modifier = if (aspectRatio == null) background(Color.Black) else this

@Composable
private fun ViewerVideoPlaceholder(poster: (@Composable () -> Unit)?, resumeFrame: ImageBitmap?, fillScreen: Boolean, modifier: Modifier) {
    when {
        poster != null -> Box(modifier.testTag(VIEWER_VIDEO_POSTER_TAG)) { poster() }
        resumeFrame != null -> ViewerResumeFrameImage(resumeFrame, fillScreen, modifier)
        else -> Box(modifier.background(Color.Black).testTag(VIEWER_VIDEO_PLACEHOLDER_TAG))
    }
}

@Composable
private fun ViewerResumeFrameImage(frame: ImageBitmap, fillScreen: Boolean, modifier: Modifier = Modifier) {
    Image(
        frame,
        contentDescription = null,
        modifier = modifier.fillMaxSize().testTag(VIEWER_VIDEO_RESUME_FRAME_TAG),
        contentScale = if (fillScreen) ContentScale.Crop else ContentScale.Fit,
    )
}

@Composable
private fun ViewerVideoSurface(
    state: ViewerVideoState,
    postId: PostId,
    diagnosticsEnabled: Boolean,
    fillScreen: Boolean,
    subtitleSizePercent: Int,
    parentHeightPx: IntState,
    viewBottomPx: FloatState,
    modifier: Modifier,
) {
    val density = LocalDensity.current
    val subtitleLift = animateDpAsState(LocalViewerSubtitleBottomLift.current, tween(TheoriaMotion.SHORT_MS), label = "Viewer subtitle lift")
    val subtitleCoverPx = { with(density) { subtitleLift.value.toPx() } - (parentHeightPx.intValue - viewBottomPx.floatValue) }
    AndroidView(
        modifier = modifier,
        factory = { context ->
            createTexturePlayerView(context).apply {
                useController = false
                bindViewerSubtitleOverlay(this, state, subtitleCoverPx(), subtitleSizePercent)
                player = state.player
                state.view = this
            }
        },
        update = { view ->
            state.view = view
            view.useController = false
            view.resizeMode = if (fillScreen) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
            bindViewerSubtitleOverlay(view, state, subtitleCoverPx(), subtitleSizePercent)
            view.player = state.player
            view.tag = if (diagnosticsEnabled) viewerVideoTestTag(postId) else null
        },
    )
}

@Composable
private fun ViewerVideoTimelineOverlay(
    state: ViewerVideoState, playback: VideoPlaybackRequest, controls: ViewerRendererControls,
    events: ViewerRendererEvents, aspectRatio: Float?, modifier: Modifier,
) {
    if (!controls.isActive && !controls.isPreloading || state.failed) return
    if (state.duration <= 0L || state.player == null) {
        ViewerPendingTimeline(controls, events, modifier) { state.position }
        return
    }
    if (controls.clipping) {
        ViewerVideoClipping(state, controls, events, modifier)
        return
    }
    ViewerChromeVisibility(controls.showControls, modifier) {
        val previews = rememberViewerScrubPreviews(state.player.takeIf { playback.previewsScrubFrames() }, playback)
        ViewerPlaybackTimeline(
            controls, events, { state.position }, state.duration,
            bufferedPositionMs = { state.bufferedPosition },
            seek = ViewerTimelineSeek(
                onStarted = { state.scrubbing = true },
                onMoved = state::scrubTo,
                onFinished = { target -> state.release(target, previews) },
                onCancelled = state::cancelScrub,
                preview = { target -> previews?.let { ViewerVideoScrubPreview(it, target) } },
            ),
            onToggled = { state.setPlaying(!controls.isPlaying && controls.isActive) },
        )
    }
    if (controls.showPassiveProgress) ViewerMediaPassiveProgress({ state.position }, state.duration, aspectRatio)
}

@Composable
private fun ViewerVideoMessage(message: String, modifier: Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) { Text(message, color = MaterialTheme.colorScheme.onBackground) }
}

internal fun viewerVideoTestTag(postId: PostId): String = "viewer_video_${postId.mediaTestTagPart()}"

private const val VIEWER_DIM_BACKDROP_ALPHA = 0.34f
internal const val VIEWER_VIDEO_PLACEHOLDER_TAG = "viewer-video-placeholder"
internal const val VIEWER_VIDEO_POSTER_TAG = "viewer-video-poster"
internal const val VIEWER_VIDEO_RESUME_FRAME_TAG = "viewer-video-resume-frame"
private const val VIEWER_RESUME_FRAME_EDGE_PX = 1080f

@Composable
internal fun rememberViewerPlayback(
    media: ImageRef,
    sourceKey: SourceKey,
    quality: com.theoriacodex.domain.model.VideoQuality,
    qualityHeight: Int?,
    streamLabel: String?,
    metered: Boolean,
    playing: Boolean,
): VideoPlaybackRequest? {
    val played = remember(media, sourceKey, quality, qualityHeight, streamLabel) { ViewerPlayedNetwork(metered) }.follow(metered, playing)
    return remember(media, sourceKey, quality, qualityHeight, streamLabel, played) {
        media.viewerPlayback(sourceKey, quality, played, qualityHeight, streamLabel)
    }
}

private class ViewerPlayedNetwork(private var metered: Boolean) {
    fun follow(current: Boolean, playing: Boolean): Boolean {
        if (!playing) metered = current
        return metered
    }
}
