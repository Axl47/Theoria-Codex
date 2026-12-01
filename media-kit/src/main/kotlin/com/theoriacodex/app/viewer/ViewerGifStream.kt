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
    display: ViewerGifRecord = ViewerGifRecord(start),
    show: (StreamedViewerGif?) -> Unit,
): ViewerGifDecoded<Movie>? = loadStreamedGif(context, location, source, current, start, show, display) { bytes -> Movie.decodeByteArray(bytes, 0, bytes.size) }

internal suspend fun <T : Any> loadStreamedGif(
    context: Context,
    location: String,
    source: SourceKey,
    current: Flow<Boolean>,
    start: MediaStart?,
    show: (StreamedViewerGif?) -> Unit,
    display: ViewerGifRecord = ViewerGifRecord(start),
    decode: (ByteArray) -> T?,
): ViewerGifDecoded<T>? {
    var decoded: ViewerGifDecoded<T>? = null
    try {
        decoded = streamViewerGif(context, location, source, current, start, show, display, decode)
    } finally {
        if (decoded == null && currentCoroutineContext().isActive) start?.attemptFailed()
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
    display: ViewerGifRecord,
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
    display: ViewerGifRecord = ViewerGifRecord(start),
    decode: (ByteArray) -> T?,
): ViewerGifDecoded<T>? = coroutineScope {
    val follow = launch(start = CoroutineStart.UNDISPATCHED) { followCurrentPage(stream, pages, start) }
    val ready = async { runCatchingPreservingCancellation { ReadyGif(stream.awaitPlayable(), start?.now()) } }
    var decoded: ViewerGifDecoded<T>? = null
    try {
        val rejected = streamUntilRejected(stream, pages, ready, start, display, show)
        val playable = ready.await().getOrThrow()
        decoded = withContext(Dispatchers.IO) { decode(playable.prepared.file.readBytes()) }?.let { ViewerGifDecoded(it, rejected) }
        if (decoded != null) {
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

private suspend fun streamUntilRejected(
    stream: ViewerGifStream,
    pages: StateFlow<Boolean>,
    ready: Deferred<Result<ReadyGif>>,
    start: MediaStart?,
    display: ViewerGifRecord,
    show: (StreamedViewerGif?) -> Unit,
): ViewerGifSource {
    var transferId = stream.transferId
    while (true) {
        val rejected = playWhileDownloading(stream, transferId, pages, ready, start, display, show)
        transferId = nextTransferOrDone(stream, rejected.transferId, ready)
        if (transferId == rejected.transferId) transferId = stream.transferId
        if (transferId == rejected.transferId) return rejected
    }
}

private suspend fun nextTransferOrDone(stream: ViewerGifStream, rejected: Long, ready: Deferred<*>): Long {
    val done = flow {
        emit(false)
        ready.join()
        emit(true)
    }
    return combine(stream.views, done) { view, finished ->
        when {
            view.transferId != rejected -> view.transferId
            finished -> rejected
            else -> null
        }
    }.filterNotNull().first()
}

private suspend fun playWhileDownloading(
    stream: ViewerGifStream,
    from: Long,
    pages: StateFlow<Boolean>,
    ready: Deferred<Result<ReadyGif>>,
    start: MediaStart?,
    display: ViewerGifRecord,
    show: (StreamedViewerGif?) -> Unit,
): ViewerGifSource {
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
            display.rejected(gif.source)
            show(null)
            return gif.source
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
        val moved = view.transferId.takeIf { it != gif.transferId } ?: failure?.let { gif.settleFailure(it, stream.view) }
        if (moved != null) return@combine moved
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

internal fun StreamedViewerGif.settleFailure(failure: Exception, latest: SpoolView): Long =
    if (latest.transferId != transferId) latest.transferId else throw failure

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

    val attempt: Long = ViewerGifSource.nextAttempt()

    val views: Flow<SpoolView> get() = lease.views

    fun streamed(transferId: Long, policy: MediaMotionStart): StreamedViewerGif =
        StreamedViewerGif(ViewerGifSource(attempt, transferId), { lease.view }, lease::read, policy, SystemClock::elapsedRealtime)

    suspend fun <T> timingFirstBytes(start: MediaStart?, block: suspend () -> T): T = lease.timingFirstBytes(start, block)

    suspend fun awaitPlayable(): PreparedGifFile = coroutineScope {
        val idle = launch { failWhenIdle(lease.views, { lease.view }, idleTimeoutMs) }
        lease.awaitPreparedGif().also { idle.cancel() }
    }
}

internal suspend fun failWhenIdle(views: Flow<SpoolView>, current: () -> SpoolView, idleTimeoutMs: Long) {
    views.collectLatest { view ->
        if (view.outcome != null) return@collectLatest
        delay(idleTimeoutMs)
        if (current() == view) throw IOException("GIF download made no progress for $idleTimeoutMs ms")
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
