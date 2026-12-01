@file:Suppress("DEPRECATION")

package com.theoriacodex.app.viewer

import android.content.Context
import android.graphics.Movie
import android.os.SystemClock
import com.theoriacodex.app.diagnostics.MediaDecoder
import com.theoriacodex.app.diagnostics.MediaMotionStart
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.spool.PreparedGifFile
import com.theoriacodex.app.media.spool.SpoolLease
import com.theoriacodex.app.media.gif.GifDecodeException
import com.theoriacodex.app.media.spool.SpoolOutcome
import com.theoriacodex.app.media.spool.SpoolView
import com.theoriacodex.app.media.spool.awaitPreparedGif
import com.theoriacodex.app.media.spool.startPath
import com.theoriacodex.app.media.spool.timingFirstBytes
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.SourceKey
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

suspend fun loadStreamedViewerGif(
    context: Context,
    location: String,
    source: SourceKey,
    current: Flow<Boolean>,
    start: MediaStart?,
    display: ViewerGifDisplay = ViewerGifDisplay(start),
    show: (StreamedViewerGif?) -> Unit,
): ViewerGifDecoded<Movie>? = loadStreamedGif(context, location, source, current, start, show, display) { bytes -> Movie.decodeByteArray(bytes, 0, bytes.size) }

internal suspend fun <T : Any> loadStreamedGif(
    context: Context,
    location: String,
    source: SourceKey,
    current: Flow<Boolean>,
    start: MediaStart?,
    show: (StreamedViewerGif?) -> Unit,
    display: ViewerGifDisplay = ViewerGifDisplay(start),
    decode: (ByteArray) -> T?,
): ViewerGifDecoded<T>? {
    var decoded: ViewerGifDecoded<T>? = null
    try {
        decoded = streamViewerGif(context, location, source, current, start, show, display, decode)
    } finally {
        if (decoded == null) {
            show(null)
            if (currentCoroutineContext().isActive) start?.attemptFailed()
        }
    }
    return decoded
}

private suspend fun <T : Any> streamViewerGif(
    context: Context,
    location: String,
    source: SourceKey,
    current: Flow<Boolean>,
    start: MediaStart?,
    show: (StreamedViewerGif?) -> Unit,
    display: ViewerGifDisplay,
    decode: (ByteArray) -> T?,
): ViewerGifDecoded<T>? = coroutineScope {
    val pages = current.stateIn(this)
    openViewerGifStream(context, source, location, viewerGifPageRole(pages.value)) { stream ->
        start?.attempt(stream.path)
        stream.timingFirstBytes(start) { streamDecoded(stream, pages, start, show, display, decode) }
    }.also { coroutineContext.cancelChildren() }
}

internal suspend fun <T : Any> streamDecoded(
    stream: ViewerGifStream,
    pages: StateFlow<Boolean>,
    start: MediaStart?,
    show: (StreamedViewerGif?) -> Unit,
    display: ViewerGifDisplay = ViewerGifDisplay(start),
    decode: (ByteArray) -> T?,
): ViewerGifDecoded<T>? = coroutineScope {
    val follow = launch(start = CoroutineStart.UNDISPATCHED) { followCurrentPage(stream, pages, start) }
    val ready = async { runCatchingPreservingCancellation { ReadyGif(stream.awaitPlayable(), start?.now()) } }
    var decoded: ViewerGifDecoded<T>? = null
    try {
        val rejected = streamUntilRejectedForGood(stream, pages, ready, start, display, show)
        val playable = ready.await().getOrThrow()
        decoded = withContext(Dispatchers.IO) { decode(playable.prepared.file.readBytes()) }?.let { ViewerGifDecoded(it, rejected.source) }
        if (decoded != null) {
            display.retireStreamed(rejected.source)
            start?.decoder = MediaDecoder.MOVIE
            playable.atMs?.let { start?.loaded(it) }
        }
        decoded
    } finally {
        follow.cancel()
        if (decoded == null) {
            display.retireAttempt(stream.attempt)
            show(null)
        }
    }
}

private suspend fun streamUntilRejectedForGood(
    stream: ViewerGifStream,
    pages: StateFlow<Boolean>,
    ready: Deferred<Result<ReadyGif>>,
    start: MediaStart?,
    display: ViewerGifDisplay,
    show: (StreamedViewerGif?) -> Unit,
): StreamedViewerGif {
    var transferId = stream.transferId
    while (true) {
        val rejected = playWhileDownloading(stream, transferId, pages, ready, start, display, show)
        transferId = coroutineScope {
            val classify = launch { classifyRejection(rejected, display, show) }
            nextTransferOrDone(stream, rejected, ready).also { classify.cancel() }
        }
        if (transferId == rejected.transferId) transferId = stream.transferId
        if (transferId == rejected.transferId) {
            display.rejected(rejected.source)
            if (!display.hasShown(rejected.source)) drop(rejected, display, show)
            return rejected
        }
        display.retire(rejected.source)
        show(null)
    }
}

private suspend fun nextTransferOrDone(stream: ViewerGifStream, rejected: StreamedViewerGif, ready: Deferred<*>): Long {
    val done = flow {
        emit(false)
        ready.join()
        emit(true)
    }
    return combine(stream.views, done, rejected.failure) { view, finished, failure ->
        when {
            view.transferId != rejected.transferId -> view.transferId
            failure != null && failure !is GifDecodeException -> throw failure
            finished -> rejected.transferId
            else -> null
        }
    }.filterNotNull().first()
}

private suspend fun classifyRejection(gif: StreamedViewerGif, display: ViewerGifDisplay, show: (StreamedViewerGif?) -> Unit) {
    val shown = gif.timeline.value != null && combine(display.latest, gif.failure) { latest, failure ->
        when {
            latest != null && latest.source == gif.source && latest.frame != null -> true
            failure is GifDecodeException && !gif.canShowFrame -> false
            else -> null
        }
    }.filterNotNull().first()
    display.rejected(gif.source)
    if (!shown) drop(gif, display, show)
}

private fun drop(gif: StreamedViewerGif, display: ViewerGifDisplay, show: (StreamedViewerGif?) -> Unit) {
    display.retireStreamed(gif.source)
    show(null)
}

private suspend fun playWhileDownloading(
    stream: ViewerGifStream,
    from: Long,
    pages: StateFlow<Boolean>,
    ready: Deferred<Result<ReadyGif>>,
    start: MediaStart?,
    display: ViewerGifDisplay,
    show: (StreamedViewerGif?) -> Unit,
): StreamedViewerGif {
    val policy = ViewerGifMotionStart.policy
    start?.motionStart = policy
    start?.decoder = MediaDecoder.STREAMING
    display.streaming()
    var transferId = from
    while (true) {
        val gif = stream.streamed(transferId, policy)
        transferId = try {
            playTransfer(gif, stream, pages, ready, start, show)
        } catch (_: GifDecodeException) {
            display.stop(gif)
            return gif
        }
        display.retire(gif.source)
        show(null)
    }
}

private suspend fun playTransfer(
    gif: StreamedViewerGif,
    stream: ViewerGifStream,
    pages: StateFlow<Boolean>,
    ready: Deferred<Result<ReadyGif>>,
    start: MediaStart?,
    show: (StreamedViewerGif?) -> Unit,
): Long {
    var shown = false
    fun showOnce() {
        if (shown || gif.timeline.value == null) return
        shown = true
        show(gif)
    }
    val readiness = flow {
        emit(null)
        emit(ready.await())
    }
    return combine(stream.views, pages, gif.failure, readiness) { view, current, failure, file ->
        if (view.transferId != gif.transferId) return@combine view.transferId
        if (failure != null) throw failure
        if (!shown) {
            gif.offer(view, current = false)
            showOnce()
        }
        if (current) {
            gif.offer(view, current = true)
            showOnce()
        }
        if (file != null) gif.settleDownload(file, stream.view, current, start)?.let { return@combine it }
        null
    }.flowOn(Dispatchers.IO).filterNotNull().first()
}

internal fun StreamedViewerGif.settleDownload(file: Result<ReadyGif>, latest: SpoolView, current: Boolean, start: MediaStart?): Long? {
    if (latest.transferId != transferId) return latest.transferId
    file.exceptionOrNull()?.let { failure ->
        if (timeline.value?.complete != true) offer(latest, current)
        if (timeline.value?.complete != true) throw failure
    }
    file.getOrNull()?.atMs?.let { start?.loaded(it) }
    return null
}

internal class ReadyGif(val prepared: PreparedGifFile, val atMs: Long?)

private suspend fun followCurrentPage(stream: ViewerGifStream, current: Flow<Boolean>, start: MediaStart?) {
    var wasCurrent: Boolean? = null
    current.collect { now ->
        when {
            wasCurrent == null -> if (start?.promoted == null) start?.promoted = false
            now && wasCurrent == false && !stream.complete -> start?.promoted = true
        }
        wasCurrent = now
        stream.role = viewerGifPageRole(now)
    }
}

internal class ViewerGifStream(private val lease: SpoolLease, private val idleTimeoutMs: Long = VIEWER_GIF_STREAM_IDLE_MS) {
    val path: MediaStartPath = lease.startPath()

    var role: AdmissionRole
        get() = lease.role
        set(value) {
            lease.role = value
        }

    val complete: Boolean get() = lease.view.outcome == SpoolOutcome.Complete

    val transferId: Long get() = lease.view.transferId

    val view: SpoolView get() = lease.view

    val attempt: Long = nextViewerGifAttempt.incrementAndGet()

    val views: Flow<SpoolView> get() = lease.views

    fun streamed(transferId: Long, policy: MediaMotionStart): StreamedViewerGif =
        StreamedViewerGif(ViewerGifSource(attempt, transferId), { lease.view }, lease::read, policy, SystemClock::elapsedRealtime)

    suspend fun <T> timingFirstBytes(start: MediaStart?, block: suspend () -> T): T = lease.timingFirstBytes(start, block)

    suspend fun awaitPlayable(): PreparedGifFile = coroutineScope {
        val idle = launch {
            lease.views.collectLatest { view ->
                if (view.outcome != null) return@collectLatest
                delay(idleTimeoutMs)
                throw IOException("GIF download made no progress for $idleTimeoutMs ms")
            }
        }
        lease.awaitPreparedGif().also { idle.cancel() }
    }
}

internal suspend fun <T> openViewerGifStream(
    context: Context,
    source: SourceKey,
    location: String,
    role: AdmissionRole,
    block: suspend (ViewerGifStream) -> T,
): T = openViewerGif(context, source, location, role) { lease -> block(ViewerGifStream(lease)) }

private const val VIEWER_GIF_STREAM_IDLE_MS = 120_000L
private val nextViewerGifAttempt = AtomicLong(0L)
