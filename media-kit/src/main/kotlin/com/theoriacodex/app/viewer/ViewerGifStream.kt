@file:Suppress("DEPRECATION")

package com.theoriacodex.app.viewer

import android.content.Context
import android.graphics.Movie
import android.os.SystemClock
import com.theoriacodex.app.diagnostics.MediaDecoder
import com.theoriacodex.app.diagnostics.MediaStreamRejection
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
    show: (StreamedViewerGif?) -> Unit,
): Movie? = loadStreamedGif(context, location, source, current, start, show) { bytes -> Movie.decodeByteArray(bytes, 0, bytes.size) }

internal suspend fun <T : Any> loadStreamedGif(
    context: Context,
    location: String,
    source: SourceKey,
    current: Flow<Boolean>,
    start: MediaStart?,
    show: (StreamedViewerGif?) -> Unit,
    decode: (ByteArray) -> T?,
): T? {
    var decoded: T? = null
    try {
        decoded = streamViewerGif(context, location, source, current, start, show, decode)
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
    decode: (ByteArray) -> T?,
): T? = coroutineScope {
    val pages = current.stateIn(this)
    openViewerGifStream(context, source, location, viewerGifPageRole(pages.value)) { stream ->
        start?.attempt(stream.path)
        stream.timingFirstBytes(start) { streamDecoded(stream, pages, start, show, decode) }
    }.also { coroutineContext.cancelChildren() }
}

internal suspend fun <T : Any> streamDecoded(
    stream: ViewerGifStream,
    pages: StateFlow<Boolean>,
    start: MediaStart?,
    show: (StreamedViewerGif?) -> Unit,
    decode: (ByteArray) -> T?,
): T? = coroutineScope {
    val follow = launch(start = CoroutineStart.UNDISPATCHED) { followCurrentPage(stream, pages, start) }
    val ready = async { runCatchingPreservingCancellation { ReadyGif(stream.awaitPlayable(), start?.now()) } }
    try {
        streamUntilRejectedForGood(stream, pages, ready, start, show)
        val playable = ready.await().getOrThrow()
        withContext(Dispatchers.IO) { decode(playable.prepared.file.readBytes()) }.also { decoded ->
            if (decoded != null) {
                start?.decoder = MediaDecoder.MOVIE
                playable.atMs?.let { start?.loaded(it) }
            } else {
                show(null)
            }
        }
    } finally {
        follow.cancel()
    }
}

private suspend fun streamUntilRejectedForGood(
    stream: ViewerGifStream,
    pages: StateFlow<Boolean>,
    ready: Deferred<Result<ReadyGif>>,
    start: MediaStart?,
    show: (StreamedViewerGif?) -> Unit,
) {
    var transferId = stream.transferId
    while (true) {
        val rejected = playWhileDownloading(stream, transferId, pages, ready, start, show)
        transferId = coroutineScope {
            val classify = launch { classifyRejection(rejected, start, show) }
            nextTransferOrDone(stream, rejected.transferId, ready).also { classify.cancel() }
        }
        if (transferId == rejected.transferId) transferId = stream.transferId
        if (transferId == rejected.transferId) {
            if (start?.streamRejection == null) start?.streamRejection = rejectionOf(rejected.hasDecodedFrame)
            if (!rejected.hasDecodedFrame) show(null)
            return
        }
        show(null)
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

private suspend fun classifyRejection(gif: StreamedViewerGif, start: MediaStart?, show: (StreamedViewerGif?) -> Unit) {
    val painted = gif.timeline.value != null && combine(gif.decoded, gif.failure) { decoded, failure ->
        when {
            decoded -> true
            failure != null -> false
            else -> null
        }
    }.filterNotNull().first()
    start?.streamRejection = rejectionOf(painted)
    if (!painted) show(null)
}

private fun rejectionOf(afterFirstFrame: Boolean) =
    if (afterFirstFrame) MediaStreamRejection.AFTER_FIRST_FRAME else MediaStreamRejection.BEFORE_FIRST_FRAME

private suspend fun playWhileDownloading(
    stream: ViewerGifStream,
    from: Long,
    pages: StateFlow<Boolean>,
    ready: Deferred<Result<ReadyGif>>,
    start: MediaStart?,
    show: (StreamedViewerGif?) -> Unit,
): StreamedViewerGif {
    val policy = ViewerGifMotionStart.policy
    start?.motionStart = policy
    start?.decoder = MediaDecoder.STREAMING
    start?.streamRejection = null
    var transferId = from
    while (true) {
        val gif = stream.streamed(transferId, policy)
        transferId = try {
            playTransfer(gif, stream, pages, ready, start, show)
        } catch (_: GifDecodeException) {
            gif.stop()
            return gif
        }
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
        if (file != null) gif.settleDownload(file, current, start)
        null
    }.flowOn(Dispatchers.IO).filterNotNull().first()
}

private fun StreamedViewerGif.settleDownload(file: Result<ReadyGif>, current: Boolean, start: MediaStart?) {
    val complete = timeline.value?.complete == true
    file.exceptionOrNull()?.let { if (!complete) throw it }
    file.getOrNull()?.atMs?.takeIf { complete || !current }?.let { start?.loaded(it) }
}

private class ReadyGif(val prepared: PreparedGifFile, val atMs: Long?)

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

    val views: Flow<SpoolView> get() = lease.views

    fun streamed(transferId: Long, policy: MediaMotionStart): StreamedViewerGif =
        StreamedViewerGif(transferId, { lease.view }, lease::read, policy, SystemClock::elapsedRealtime)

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
