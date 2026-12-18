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
import com.theoriacodex.app.media.gif.GifDecodeException
import com.theoriacodex.app.media.retimeGifForMovie
import com.theoriacodex.app.media.spool.SpoolLease
import com.theoriacodex.app.media.spool.SpoolOutcome
import com.theoriacodex.app.media.spool.SpoolView
import com.theoriacodex.app.media.spool.startPath
import com.theoriacodex.app.media.spool.timingFirstBytes
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun decodeViewerGifMovie(bytes: ByteArray): Movie? = retimeGifForMovie(bytes).let { Movie.decodeByteArray(it, 0, it.size) }

suspend fun loadStreamedViewerGif(
    context: Context,
    location: String,
    source: SourceKey,
    current: Flow<Boolean>,
    start: MediaStart?,
    display: ViewerGifRecord = ViewerGifRecord(start),
    show: (StreamedViewerGif?) -> Unit,
): ViewerGifDecoded<Movie>? = loadStreamedGif(context, location, source, current, start, show, display, ::decodeViewerGifMovie)

internal suspend fun <T : Any> loadStreamedGif(
    context: Context,
    location: String,
    source: SourceKey,
    current: Flow<Boolean>,
    start: MediaStart?,
    show: (StreamedViewerGif?) -> Unit,
    display: ViewerGifRecord = ViewerGifRecord(start),
    decode: (ByteArray) -> T?,
): ViewerGifDecoded<T>? = reportingFailedAttempt(start) { streamViewerGif(context, location, source, current, start, show, display, decode) }

suspend fun loadLocalViewerGif(
    context: Context,
    location: String,
    current: Flow<Boolean>,
    start: MediaStart?,
    display: ViewerGifRecord = ViewerGifRecord(start),
    show: (StreamedViewerGif?) -> Unit,
): ViewerGifDecoded<Movie>? {
    val stream = withContext(Dispatchers.IO) { localViewerGifStream(context, location) } ?: return null
    return reportingFailedAttempt(start) {
        coroutineScope {
            start?.attempt(stream.path)
            streamDecoded(stream, current.stateIn(this), start, show, display, ::decodeViewerGifMovie).also { coroutineContext.cancelChildren() }
        }
    }
}

private suspend fun <T : Any> reportingFailedAttempt(start: MediaStart?, load: suspend () -> T?): T? {
    var decoded: T? = null
    try {
        decoded = load()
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
    val complete = async { runCatchingPreservingCancellation { ReadyGif(stream.awaitComplete(), start?.now()) } }
    var decoded: ViewerGifDecoded<T>? = null
    try {
        val rejected = streamTransfers(stream, pages, complete, start, display, show)
        val playable = complete.await().getOrThrow()
        decoded = withContext(stream.io) {
            playable.gif.readWithinLimits()?.let(decode)
        }?.let { ViewerGifDecoded(it, rejected) }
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

@OptIn(ExperimentalCoroutinesApi::class)
private suspend fun streamTransfers(
    stream: ViewerGifStream,
    pages: StateFlow<Boolean>,
    complete: Deferred<Result<ReadyGif>>,
    start: MediaStart?,
    display: ViewerGifRecord,
    show: (StreamedViewerGif?) -> Unit,
): ViewerGifSource {
    val policy = ViewerGifMotionStart.policy
    start?.motionStart = policy
    start?.decoder = MediaDecoder.STREAMING
    return stream.views.map { it.transferId }.distinctUntilChanged().transformLatest { transferId ->
        runTransfer(stream, transferId, policy, pages, complete, start, display, show)?.let { emit(it) }
    }.first()
}

private suspend fun runTransfer(
    stream: ViewerGifStream, transferId: Long, policy: MediaMotionStart, pages: StateFlow<Boolean>,
    complete: Deferred<Result<ReadyGif>>, start: MediaStart?, display: ViewerGifRecord, show: (StreamedViewerGif?) -> Unit,
): ViewerGifSource? {
    display.streaming()
    val gif = stream.streamed(transferId, policy)
    val rejected = AtomicBoolean(false)
    var failed = false
    return try {
        runTransferScope(gif, stream, pages, complete, start, show, rejected::get) {
            rejected.set(true)
            display.rejected(gif.source)
            show(null)
            gif.release()
        }
    } catch (failure: IOException) {
        if (stream.transferId != transferId) null else {
            currentCoroutineContext().ensureActive()
            failed = true
            throw failure
        }
    } finally {
        if (!rejected.get() && !failed && stream.transferId != transferId) { display.retire(gif.source); show(null) }
    }
}

private suspend fun runTransferScope(
    gif: StreamedViewerGif, stream: ViewerGifStream, pages: StateFlow<Boolean>,
    complete: Deferred<Result<ReadyGif>>, start: MediaStart?, show: (StreamedViewerGif?) -> Unit,
    isRejected: () -> Boolean, onRejected: () -> Unit,
): ViewerGifSource? = coroutineScope {
    val idle = launch {
        failWhenIdle(stream.views.takeWhile { it.transferId == gif.transferId }, stream.idleTimeoutMs) {
            gif.timeline.value?.complete == true && !isRejected()
        }
    }
    try {
        streamSingleTransfer(gif, stream, pages, complete, start, show)
        null
    } catch (_: GifDecodeException) {
        if (stream.transferId != gif.transferId) null else {
            onRejected()
            complete.join()
            gif.source.takeIf { stream.transferId == gif.transferId }
        }
    } finally {
        idle.cancel()
    }
}

private suspend fun streamSingleTransfer(
    gif: StreamedViewerGif, stream: ViewerGifStream, pages: StateFlow<Boolean>,
    complete: Deferred<Result<ReadyGif>>, start: MediaStart?, show: (StreamedViewerGif?) -> Unit,
) {
    var shown = false
    fun showOnce() { if (!shown && gif.timeline.value != null) { shown = true; show(gif) } }
    val transferViews = stream.views.takeWhile { it.transferId == gif.transferId }
    val completion = flow { emit(null); emit(complete.await()) }
    combine(transferViews, pages, gif.failure, completion) { view, current, failure, file ->
        if (failure != null) throw failure
        if (!shown) { gif.offer(view, current = false); showOnce() }
        if (current) { gif.offer(view, current = true); showOnce() }
        if (file != null) settleComplete(gif, file, stream.view, current, start)
    }.flowOn(stream.io).collect()
}

private fun settleComplete(gif: StreamedViewerGif, file: Result<ReadyGif>, latest: SpoolView, current: Boolean, start: MediaStart?) {
    if (latest.transferId != gif.transferId) return
    file.exceptionOrNull()?.let { failure ->
        if (gif.timeline.value?.complete != true) gif.offer(latest, current)
        if (gif.timeline.value?.complete != true) throw failure
    }
    file.getOrNull()?.atMs?.let { start?.loaded(it) }
}

internal class ReadyGif(val gif: CompleteViewerGif, val atMs: Long?)

internal fun interface CompleteViewerGif {
    fun readWithinLimits(): ByteArray?
}

internal fun File.completeViewerGif() = CompleteViewerGif { readViewerGifWithinLimitsOrNull(this) }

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

internal class ViewerGifStream(
    val path: MediaStartPath,
    private val currentView: () -> SpoolView,
    val views: Flow<SpoolView>,
    private val readSpool: (SpoolView, Long, ByteArray, Int, Int) -> Int,
    private val awaitFile: suspend () -> CompleteViewerGif,
    val idleTimeoutMs: Long = VIEWER_GIF_STREAM_IDLE_MS,
    val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    constructor(lease: SpoolLease, idleTimeoutMs: Long = VIEWER_GIF_STREAM_IDLE_MS) : this(
        lease.startPath(), { lease.view }, lease.views, lease::read, { lease.awaitComplete().completeViewerGif() }, idleTimeoutMs,
    ) {
        this.lease = lease
    }

    private var lease: SpoolLease? = null
    private var localRole: AdmissionRole = AdmissionRole.ACTIVE
    var role: AdmissionRole
        get() = lease?.role ?: localRole
        set(value) { lease?.let { it.role = value } ?: run { localRole = value } }

    val complete: Boolean get() = view.outcome == SpoolOutcome.Complete
    val transferId: Long get() = view.transferId
    val view: SpoolView get() = currentView()
    val attempt: Long = ViewerGifSource.nextAttempt()

    fun streamed(transferId: Long, policy: MediaMotionStart): StreamedViewerGif =
        StreamedViewerGif(ViewerGifSource(attempt, transferId), currentView, readSpool, policy, clock)

    suspend fun <T> timingFirstBytes(start: MediaStart?, block: suspend () -> T): T =
        lease.let { active -> if (active != null) active.timingFirstBytes(start, block) else block() }
    suspend fun awaitComplete(): CompleteViewerGif = awaitFile()
}

internal suspend fun failWhenIdle(views: Flow<SpoolView>, idleTimeoutMs: Long, skip: () -> Boolean = { false }) {
    views.collectLatest { view ->
        if (view.outcome != null) return@collectLatest
        while (true) {
            delay(idleTimeoutMs)
            if (!skip()) throw IOException("GIF download made no progress for $idleTimeoutMs ms")
        }
    }
}

internal suspend fun <T> openViewerGifStream(
    context: Context, source: SourceKey, location: String, role: AdmissionRole, block: suspend (ViewerGifStream) -> T,
): T = openViewerGif(context, source, location, role) { lease -> block(ViewerGifStream(lease)) }

private const val VIEWER_GIF_STREAM_IDLE_MS = 120_000L
