package com.theoriacodex.app.viewer

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.theoriacodex.app.diagnostics.MediaContainer
import com.theoriacodex.app.diagnostics.MediaFailure
import com.theoriacodex.app.diagnostics.MediaKind
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.search.rememberFeedCardGate
import com.theoriacodex.sources.http.heldHost
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.stateIn

@Composable
fun PixivUgoiraPlayer(
    postId: String,
    client: PixivUgoiraClient,
    controls: ViewerRendererControls,
    events: ViewerRendererEvents,
    contentDescription: String?,
    sizeBucket: UgoiraSizeBucket,
    modifier: Modifier = Modifier,
    mediaModifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Fit,
    loadingPreview: (@Composable () -> Unit)? = null,
) {
    val load = remember(postId, client, sizeBucket, controls.loadGeneration) { UgoiraLoad(client.cached(postId, sizeBucket)) }
    val shouldLoad = controls.isActive || controls.isPreloading
    val active = rememberUpdatedState(controls.isActive)
    val gate = rememberFeedCardGate()
    DisposableEffect(load) { onDispose { load.start?.finish() } }
    LaunchedEffect(load, shouldLoad) {
        if (shouldLoad && sizeBucket == UgoiraSizeBucket.VIEWER) load.startTiming()
        load.clearFailure()
        load.show(client.cached(postId, sizeBucket))
        if (load.playback != null || !shouldLoad) return@LaunchedEffect
        if (sizeBucket == UgoiraSizeBucket.CARD) gate.awaitStart()
        retryingFeedCard {
            listOfNotNull(client.loadInto(load, postId, sizeBucket, active, events).takeIf { sizeBucket == UgoiraSizeBucket.CARD })
        }
    }
    val playback = load.playback
    if (playback == null) {
        UgoiraLoadingState(load.errorMessage, load.held, modifier, loadingPreview) { ViewerPendingTimeline(controls, events, Modifier) }
        return
    }
    UgoiraLoadedPlayer(playback, load, controls, events, contentDescription, contentScale, modifier, mediaModifier)
}

private suspend fun PixivUgoiraClient.loadInto(
    load: UgoiraLoad,
    postId: String,
    sizeBucket: UgoiraSizeBucket,
    active: State<Boolean>,
    events: ViewerRendererEvents,
): Throwable? {
    var failure: Throwable? = null
    coroutineScope {
        val role = snapshotFlow { ugoiraRole(sizeBucket, active.value) }.stateIn(this)
        observeLoad(postId, sizeBucket, role).collect { result ->
            failure = result.exceptionOrNull()
            result.onSuccess { load.playback = it; load.start?.loaded() }.onFailure { error ->
                load.fail(error, card = sizeBucket == UgoiraSizeBucket.CARD)?.let { events.onError(it) }
            }
        }
        coroutineContext.cancelChildren()
    }
    return failure
}

private class UgoiraLoad(initial: UgoiraPlayback?) {
    var playback by mutableStateOf(initial)
    var errorMessage by mutableStateOf<String?>(null)
    var held by mutableStateOf(false)
    var start by mutableStateOf<MediaStart?>(null)

    fun startTiming() {
        if (start == null) start = MediaStart(MediaKind.UGOIRA, MediaSurface.VIEWER).apply { container = MediaContainer.ZIP }
    }

    fun clearFailure() {
        errorMessage = null
        held = false
    }

    fun fail(error: Throwable, card: Boolean): String? {
        playback = null
        val waitsOutHold = error.heldHost != null
        if (waitsOutHold) start?.discard() else start?.finish(MediaFailure.OTHER)
        held = card && waitsOutHold
        if (held) return null
        return (error.message ?: "Could not load animation").also { errorMessage = it }
    }

    fun show(cached: UgoiraPlayback?) {
        playback = cached ?: playback?.takeIf { it.isComplete }
        if (playback == null) return
        if (cached != null) start?.path = MediaStartPath.CACHE
        start?.loaded()
    }
}

@Composable
private fun UgoiraLoadedPlayer(
    playback: UgoiraPlayback,
    load: UgoiraLoad,
    controls: ViewerRendererControls,
    events: ViewerRendererEvents,
    contentDescription: String?,
    contentScale: ContentScale,
    modifier: Modifier,
    mediaModifier: Modifier,
) {
    val frameEndsMs = remember(playback.frameDelaysMs) { ugoiraFrameEndsMs(playback.frameDelaysMs) }
    val decodeAttempt = playback.frames.first()
    val frames = rememberAnimatedFrames(
        load, decodeAttempt, frameEndsMs, durationMs = frameEndsMs.last(), controls = controls, events = events,
        availableUntilMs = frameEndsMs[playback.frames.lastIndex],
    )
    val frameIndex by remember(frames, frameEndsMs) {
        derivedStateOf { animationFrameIndexAt(frames.positionMs, frameEndsMs) }
    }
    val shownIndex = frameIndex.coerceAtMost(playback.frames.lastIndex)
    val frame = playback.frames[shownIndex]
    val drawn = load.start?.let { start ->
        remember(start) { UgoiraFrameStamp(start) }.also { stamp ->
            stamp.index = shownIndex
            stamp.fromPrefix = playback.streamed
        }.modifier
    } ?: Modifier
    if (!controls.showControls && !controls.showPassiveProgress) {
        val imageModifier = remember(modifier, mediaModifier, drawn) { modifier.then(mediaModifier).then(drawn) }
        Image(frame.bitmap.asImageBitmap(), contentDescription, imageModifier, contentScale = contentScale)
        return
    }
    AnimatedFramesPlayer(
        frames, controls, events, viewerAspectRatio(frame.bitmap.width, frame.bitmap.height), modifier,
        preview = { target -> UgoiraPreviewFrame(playback, frameEndsMs, target) },
    ) {
        val imageModifier = remember(mediaModifier, drawn) { Modifier.fillMaxSize().then(mediaModifier).then(drawn) }
        Image(frame.bitmap.asImageBitmap(), contentDescription, imageModifier, contentScale = contentScale)
    }
}

private class UgoiraFrameStamp(private val start: MediaStart) {
    var index = 0
    var fromPrefix = false
    private var timing = true
    val modifier = Modifier.drawWithContent {
        drawContent()
        if (timing) timing = start.frameShown(index, fromPrefix = fromPrefix)
    }
}

private fun ugoiraFrameEndsMs(frameDelaysMs: List<Int>): LongArray {
    var endMs = 0L
    return LongArray(frameDelaysMs.size) { index ->
        endMs += frameDelaysMs[index].coerceAtLeast(16)
        endMs
    }
}

@Composable
private fun UgoiraPreviewFrame(playback: UgoiraPlayback, frameEndsMs: LongArray, targetMs: Long) {
    val index = animationFrameIndexAt(targetMs.coerceAtMost(frameEndsMs.last() - 1L), frameEndsMs)
    val frame = playback.frames.getOrNull(index)
    if (frame != null) Image(frame.bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
    else Text("Preview buffering", color = Color.White)
}

@Composable
private fun UgoiraLoadingState(
    errorMessage: String?,
    held: Boolean,
    modifier: Modifier,
    loadingPreview: (@Composable () -> Unit)?,
    pendingTimeline: @Composable () -> Unit,
) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        loadingPreview?.invoke()
        when {
            errorMessage != null -> Text(
                text = errorMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onBackground,
            )
            held -> Unit
            else -> {
                CircularProgressIndicator()
                Box(Modifier.align(Alignment.BottomCenter)) { pendingTimeline() }
            }
        }
    }
}
