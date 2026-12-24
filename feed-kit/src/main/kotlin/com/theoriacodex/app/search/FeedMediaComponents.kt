@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.search

import android.content.Context
import android.graphics.drawable.Animatable
import android.os.SystemClock
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.memory.MemoryCache
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.theoriacodex.app.diagnostics.noteMediaRetry
import com.theoriacodex.app.diagnostics.noteMediaSource
import com.theoriacodex.app.media.MediaRequestFactory
import com.theoriacodex.app.media.isMediaNetworkMetered
import com.theoriacodex.app.media.spool.ProgressiveGif
import com.theoriacodex.app.diagnostics.noteMediaDemand
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.FirstFrameTraceGate
import com.theoriacodex.app.viewer.VIDEO_DECODER_RETRY_DELAY_MS
import com.theoriacodex.app.viewer.isRetryableDecoderError
import com.theoriacodex.app.viewer.MediaTraceSections
import com.theoriacodex.app.viewer.VideoPlaybackRequest
import com.theoriacodex.app.viewer.VideoPlayerLease
import com.theoriacodex.app.viewer.FeedPreviewPlayerPool
import com.theoriacodex.app.viewer.createTexturePlayerView
import com.theoriacodex.app.viewer.feedPreviewPlayback
import com.theoriacodex.app.viewer.playbackDiagnosticsSemantics
import com.theoriacodex.app.viewer.traceMediaSection
import com.theoriacodex.app.viewer.videoPlaybackInfrastructure
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.delay

@Composable
internal fun SearchVideoPreview(
    media: ImageRef,
    postId: PostId,
    mediaIndex: Int,
    sourceKey: SourceKey,
    playbackDiagnosticsEnabled: Boolean,
    isActive: Boolean,
    keepLeaseWhileInactive: Boolean,
    modifier: Modifier = Modifier,
    resolvedPlayback: VideoPlaybackRequest? = null,
    autoplayProbe: FeedAutoplayProbe? = null,
    cardActivation: FeedVideoActivation? = null,
    isRetry: Boolean = false,
    previewModel: Any? = null,
    onPlaybackError: (PlaybackException?) -> Unit = {},
    onDurationKnown: (Long) -> Unit = {},
) {
    val activation = cardActivation ?: remember(postId, mediaIndex, sourceKey) { FeedVideoActivation() }
    val playback = resolvedPlayback ?: rememberCardVideoPlayback(media, sourceKey, activation)
    if (playback == null) {
        onPlaybackError(null)
        return
    }

    val gate = rememberFeedCardGate()
    val leaseHandle = remember(playback, sourceKey) { FeedVideoLeaseHandle() }
    val leaseWanted = rememberFeedVideoLeaseWanted(
        handle = leaseHandle,
        playback = playback,
        sourceKey = sourceKey,
        isActive = isActive,
        keepLeaseWhileInactive = keepLeaseWhileInactive,
        gate = gate,
        activation = activation,
    )
    FeedAutoplayLeaseWantedEffect(autoplayProbe, leaseWanted)
    if (!leaseWanted) {
        UnpreparedSearchVideoPreview(
            postId = postId,
            previewModel = previewModel,
            modifier = modifier,
        )
        return
    }

    val playerState = rememberFeedPreviewPlayerState(
        mediaKey = ViewerMediaKey(postId, mediaIndex),
        playback = playback,
        sourceKey = sourceKey,
        isActive = isActive,
        activation = activation,
        gate = gate,
        autoplayProbe = autoplayProbe,
        leaseHandle = leaseHandle,
        isRetry = isRetry,
        onPlaybackError = onPlaybackError,
        onDurationKnown = onDurationKnown,
    )
    StandingFrameRateHold { playerState.isActuallyPlaying && !gate.pacesPlayerStart }
    PreparedSearchVideoPreview(
        state = playerState,
        postId = postId,
        previewModel = previewModel,
        playbackDiagnosticsEnabled = playbackDiagnosticsEnabled,
        onBeforeInflate = { if (isActive) activation.begin() },
        modifier = modifier,
    )
}

private class FeedVideoLeaseHandle {
    var shouldLease by mutableStateOf(false)
}

@Composable
private fun rememberFeedVideoLeaseWanted(
    handle: FeedVideoLeaseHandle,
    playback: VideoPlaybackRequest,
    sourceKey: SourceKey,
    isActive: Boolean,
    keepLeaseWhileInactive: Boolean,
    gate: FeedCardGate,
    activation: FeedVideoActivation,
): Boolean {
    val wanted = when {
        isActive -> handle.shouldLease || gate.canStartImmediately
        keepLeaseWhileInactive -> handle.shouldLease
        else -> false
    }
    LaunchedEffect(playback, sourceKey, isActive, keepLeaseWhileInactive) {
        if (!isActive) {
            if (!wanted) {
                handle.shouldLease = false
                activation.end()
                return@LaunchedEffect
            }
            activation.stopWaiting()
            delay(FEED_PLAYER_RELEASE_GRACE_MS)
            handle.shouldLease = false
            return@LaunchedEffect
        }
        activation.begin()
        gate.awaitStart()
        handle.shouldLease = true
    }
    return wanted
}

@Composable
private fun UnpreparedSearchVideoPreview(
    postId: PostId,
    previewModel: Any?,
    modifier: Modifier,
) {
    Box(modifier = modifier.testTag(searchVideoTestTag(postId))) {
        if (previewModel != null) {
            FeedAsyncImage(
                model = previewModel,
                contentDescription = null,
                contentScale = LocalCardMediaScale.current,
                modifier = Modifier.fillMaxSize(),
                isActive = false,
            )
        }
    }
}

@Composable
private fun rememberFeedPreviewPlayerState(
    mediaKey: ViewerMediaKey,
    playback: VideoPlaybackRequest,
    sourceKey: SourceKey,
    isActive: Boolean,
    activation: FeedVideoActivation,
    gate: FeedCardGate,
    autoplayProbe: FeedAutoplayProbe?,
    leaseHandle: FeedVideoLeaseHandle,
    isRetry: Boolean,
    onPlaybackError: (PlaybackException?) -> Unit,
    onDurationKnown: (Long) -> Unit,
): FeedPreviewPlayerState {
    val context = LocalContext.current
    val state = remember(mediaKey, playback, sourceKey) { FeedPreviewPlayerState(activation) }
    val latestOnPlaybackError by rememberUpdatedState(onPlaybackError)
    val latestOnDurationKnown by rememberUpdatedState(onDurationKnown)
    val latestIsActive by rememberUpdatedState(isActive)

    DisposableEffect(mediaKey, playback, sourceKey) {
        state.reset()
        leaseHandle.shouldLease = true
        activation.begin()
        val infrastructure = context.videoPlaybackInfrastructure()
        val pool = infrastructure.feedPreviewPlayerPool
        val lease = traceMediaSection(MediaTraceSections.PREVIEW_PREPARE) {
            pool.acquire(
                location = playback.location,
                headers = playback.headers,
                paced = gate.pacesPlayerStart,
                mime = playback.mime,
                isCardRetry = isRetry,
            )
        }
        val player = lease.player
        player.noteMediaSource(sourceKey.id)
        player.noteMediaDemand(demandedAtMs = activation.activatedAtMs, resolvedAtMs = activation.resolvedAtMs)
        val handoff = infrastructure.feedPositionHandoff.bind(mediaKey) { positionMs ->
            traceMediaSection(MediaTraceSections.PREVIEW_HANDOFF_SEEK) { player.seekTo(positionMs) }
        }
        val listener = feedPreviewPlayerListener(
            state = state,
            player = player,
            isActive = { latestIsActive },
            onPlaybackError = { error -> latestOnPlaybackError(error) },
            onDurationKnown = { durationMs -> latestOnDurationKnown(durationMs) },
        )
        bindFeedPreviewPlayer(state, lease, listener) { durationMs -> latestOnDurationKnown(durationMs) }
        if (latestIsActive) syncFeedPreviewPlayback(player, isActive = true)
        autoplayProbe?.leased = true
        activation.holdPlayback(playback)
        onDispose {
            activation.holdPlayback(null)
            autoplayProbe?.leased = false
            leaseHandle.shouldLease = false
            if (state.didNotifyError) activation.presentation.onSurfaceAbandoned() else activation.end()
            handoff.close()
            recycleFeedPreviewPlayer(state, lease, listener, pool)
        }
    }

    FeedPreviewPlaybackEffect(state, isActive)
    return state
}

@Composable
private fun FeedPreviewPlaybackEffect(state: FeedPreviewPlayerState, isActive: Boolean) {
    val context = LocalContext.current
    LaunchedEffect(state.player, isActive, state.retryingError) {
        val player = state.player ?: return@LaunchedEffect
        if (isActive && state.retryingError != null) {
            delay(VIDEO_DECODER_RETRY_DELAY_MS)
            if (state.retryingError == null) return@LaunchedEffect
            state.retryingError = null
            traceMediaSection(MediaTraceSections.PREVIEW_PLAYER_PREPARE) { player.prepare() }
        } else if (isActive) {
            player.noteMediaDemand(demandedAtMs = SystemClock.elapsedRealtime())
            runCatching { state.lease?.let(context.videoPlaybackInfrastructure().feedPreviewPlayerPool::resume) }
        }
        syncFeedPreviewPlayback(player, isActive)
    }
}

private fun bindFeedPreviewPlayer(
    state: FeedPreviewPlayerState,
    lease: VideoPlayerLease,
    listener: Player.Listener,
    onDurationKnown: (Long) -> Unit,
) {
    val player = lease.player
    traceMediaSection(MediaTraceSections.PREVIEW_LISTENER_BIND) {
        player.addListener(listener)
        state.lease = lease
        state.player = player
        state.playerView?.let { state.showPlayerIn(it, player) }
        publishReadyFeedDuration(state, player, onDurationKnown)
    }
}

private fun syncFeedPreviewPlayback(player: ExoPlayer, isActive: Boolean) {
    runCatching {
        if (player.playWhenReady != isActive || (isActive && !player.isPlaying)) {
            traceMediaSection(MediaTraceSections.PREVIEW_PLAY_PAUSE) {
                player.playWhenReady = isActive
                if (isActive) player.play() else player.pause()
            }
        }
    }
}

private fun feedPreviewPlayerListener(
    state: FeedPreviewPlayerState,
    player: ExoPlayer,
    isActive: () -> Boolean,
    onPlaybackError: (PlaybackException?) -> Unit,
    onDurationKnown: (Long) -> Unit,
): Player.Listener {
    val firstFrameTraceGate = FirstFrameTraceGate()
    return object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            traceMediaSection(MediaTraceSections.PREVIEW_PLAYER_EVENT) {
                if (state.player !== player || playbackState != Player.STATE_READY) return
                publishReadyFeedDuration(state, player, onDurationKnown)
                if (!isActive()) return
                runCatching {
                    player.playWhenReady = true
                    player.play()
                }
            }
        }

        override fun onRenderedFirstFrame() {
            traceMediaSection(MediaTraceSections.PREVIEW_PLAYER_EVENT) {
                if (state.hasRenderedFirstFrame) return
                firstFrameTraceGate.recordOnce(MediaTraceSections.PREVIEW_FIRST_FRAME)
                state.activation.firstFrameShown()
                state.hasRenderedFirstFrame = true
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            traceMediaSection(MediaTraceSections.PREVIEW_PLAYER_EVENT) {
                state.isActuallyPlaying = isPlaying
            }
        }

        override fun onPlayerErrorChanged(error: PlaybackException?) {
            traceMediaSection(MediaTraceSections.PREVIEW_PLAYER_EVENT) {
                if (error == null || player.playerError == null || state.didNotifyError || state.didRetryDecoder) return
                if (!isRetryableDecoderError(error.errorCode)) return
                state.didRetryDecoder = true
                state.retryingError = error
                player.noteMediaRetry(error)
                com.theoriacodex.domain.diagnostics.Diagnostics.report("playback", "Feed video retries: ${error.errorCodeName}", error)
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            traceMediaSection(MediaTraceSections.PREVIEW_PLAYER_EVENT) {
                if (state.didNotifyError || error === state.retryingError || player.playerError == null) return
                state.didNotifyError = true
                state.retryingError = null
                com.theoriacodex.domain.diagnostics.Diagnostics.report("playback", "Feed video error: ${error.errorCodeName}", error)
                onPlaybackError(error)
            }
        }
    }
}

private fun publishReadyFeedDuration(
    state: FeedPreviewPlayerState,
    player: ExoPlayer,
    onDurationKnown: (Long) -> Unit,
) {
    val durationMs = player.duration
    if (!state.didPublishDuration && durationMs > 0L && durationMs != C.TIME_UNSET) {
        state.didPublishDuration = true
        onDurationKnown(durationMs)
    }
}

private fun recycleFeedPreviewPlayer(
    state: FeedPreviewPlayerState,
    lease: VideoPlayerLease,
    listener: Player.Listener,
    pool: FeedPreviewPlayerPool,
) {
    traceMediaSection(MediaTraceSections.PREVIEW_LISTENER_BIND) { lease.player.removeListener(listener) }
    runCatching { state.playerView?.let { state.showPlayerIn(it, null) } }
    pool.recycle(lease, retainBinding = lease.player.playerError == null)
    if (state.player === lease.player) state.player = null
    if (state.lease === lease) state.lease = null
    state.isActuallyPlaying = false
    state.playerView = null
}

@Composable
private fun PreparedSearchVideoPreview(
    state: FeedPreviewPlayerState,
    postId: PostId,
    previewModel: Any?,
    playbackDiagnosticsEnabled: Boolean,
    onBeforeInflate: () -> Unit,
    modifier: Modifier,
) {
    Box(
        modifier = modifier
            .testTag(searchVideoTestTag(postId))
            .then(
                playbackDiagnosticsSemantics(
                    enabled = playbackDiagnosticsEnabled,
                    isPlaying = state.isActuallyPlaying,
                    surface = "Search",
                )?.let { diagnostics ->
                    Modifier.semantics {
                        stateDescription = diagnostics.stateDescription
                        contentDescription = diagnostics.contentDescription
                    }
                } ?: Modifier,
            ),
    ) {
        val resizing = if (LocalCardMediaScale.current == ContentScale.Fit) AspectRatioFrameLayout.RESIZE_MODE_FIT else AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { factoryContext ->
                onBeforeInflate()
                traceMediaSection(MediaTraceSections.PREVIEW_VIEW_INFLATE) {
                    createTexturePlayerView(factoryContext)
                }.apply {
                    state.showPlayerIn(this, state.player)
                    useController = false
                    state.playerView = this
                    isClickable = false
                    isFocusable = false
                }
            },
            update = { playerView ->
                state.playerView = playerView
                playerView.useController = false
                playerView.resizeMode = resizing
                state.showPlayerIn(playerView, state.player)
                playerView.isClickable = false
                playerView.isFocusable = false
            },
            onReset = { playerView ->
                if (state.playerView === playerView) state.playerView = null
                state.showPlayerIn(playerView, null)
            },
            onRelease = { playerView ->
                if (state.playerView === playerView) state.playerView = null
                state.showPlayerIn(playerView, null)
            },
        )
        if (!state.hasRenderedFirstFrame && previewModel != null) {
            FeedAsyncImage(
                model = previewModel,
                contentDescription = null,
                contentScale = LocalCardMediaScale.current,
                modifier = Modifier.fillMaxSize(),
                isActive = true,
            )
        }
    }
}

private class FeedPreviewPlayerState(val activation: FeedVideoActivation) {
    var lease: VideoPlayerLease? = null
    var player by mutableStateOf<ExoPlayer?>(null)
    var playerView: PlayerView? = null
    var didNotifyError = false
    var didPublishDuration = false
    var didRetryDecoder = false
    var retryingError by mutableStateOf<PlaybackException?>(null)
    var hasRenderedFirstFrame by mutableStateOf(false)
    var isActuallyPlaying by mutableStateOf(false)

    fun reset() {
        didNotifyError = false
        didPublishDuration = false
        didRetryDecoder = false
        retryingError = null
        hasRenderedFirstFrame = false
        isActuallyPlaying = false
    }

    fun showPlayerIn(playerView: PlayerView, player: ExoPlayer?) {
        if (playerView.player === player) return
        val section = if (player == null) MediaTraceSections.PREVIEW_SURFACE_DETACH else MediaTraceSections.PREVIEW_SURFACE_ATTACH
        traceMediaSection(section) { playerView.player = player }
        if (player != null) activation.presentation.onSurfaceAttached()
    }
}

fun buildFeedImageRequest(
    context: Context,
    url: String,
    sourceKey: SourceKey,
    decodeSize: FeedPreviewDecodeSize,
    placeholderMemoryCacheKey: MemoryCache.Key? = null,
    progressiveGif: ProgressiveGif? = null,
    isCardRetry: Boolean = false,
): ImageRequest {
    return MediaRequestFactory.imageRequest(
        context = context,
        url = url,
        sourceKey = sourceKey,
        crossfade = false,
        allowHardware = true,
        targetWidthPx = decodeSize.widthPx,
        targetHeightPx = decodeSize.heightPx,
        progressiveGif = progressiveGif,
        isCardRetry = isCardRetry,
    ).newBuilder().placeholderMemoryCacheKey(placeholderMemoryCacheKey).build()
}

@Composable
internal fun FeedAsyncImage(
    model: Any?,
    contentDescription: String?,
    contentScale: ContentScale,
    isActive: Boolean,
    modifier: Modifier = Modifier,
    onSuccess: ((SuccessResult) -> Unit)? = null,
    onError: ((AsyncImagePainter.State.Error) -> Unit)? = null,
) {
    var animatable by remember(model) { mutableStateOf<Animatable?>(null) }
    DisposableEffect(animatable, isActive) {
        if (isActive) animatable?.start() else animatable?.stop()
        onDispose { animatable?.stop() }
    }
    AsyncImage(
        model = model,
        contentDescription = contentDescription,
        contentScale = contentScale,
        modifier = modifier,
        onSuccess = { state ->
            animatable = state.result.drawable as? Animatable
            onSuccess?.invoke(state.result)
        },
        onError = { state ->
            animatable = null
            onError?.invoke(state)
        },
    )
}
