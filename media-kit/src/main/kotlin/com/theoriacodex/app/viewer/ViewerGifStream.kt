@file:Suppress("DEPRECATION")

package com.theoriacodex.app.viewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Movie
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.theoriacodex.app.diagnostics.MediaDecoder
import com.theoriacodex.app.diagnostics.MediaMotionStart
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.spool.FirstFrameStep
import com.theoriacodex.app.media.spool.PreparedGifFile
import com.theoriacodex.app.media.spool.SpoolLease
import com.theoriacodex.app.media.gif.GifDecodeException
import com.theoriacodex.app.media.spool.SpoolOutcome
import com.theoriacodex.app.media.spool.SpoolView
import com.theoriacodex.app.media.spool.awaitPreparedGif
import com.theoriacodex.app.media.spool.firstGifFrameSteps
import com.theoriacodex.app.media.spool.startPath
import com.theoriacodex.app.media.spool.timingFirstBytes
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.SourceKey
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class ViewerGifPoster internal constructor(
    val start: MediaStart?,
    private val render: (ByteArray) -> ImageBitmap?,
    private val publish: suspend (() -> Unit) -> Unit,
) {
    constructor(start: MediaStart?) : this(start, ::renderFirstGifFrame, { block -> withContext(Dispatchers.Main) { block() } })

    var frame by mutableStateOf<ImageBitmap?>(null)
        private set

    @Volatile private var shownDigest: ByteArray? = null

    @Volatile private var shownTransfer: Long? = null

    @Volatile private var released = false
    private var transferId: Long? = null

    suspend fun offer(prefix: ByteArray, current: () -> Boolean = { true }) = paint(prefix, null, current)

    private suspend fun paint(prefix: ByteArray, transfer: Long?, current: () -> Boolean) {
        val digest = MessageDigest.getInstance("SHA-256").digest(prefix)
        if (shownDigest?.contentEquals(digest) == true) return
        val bitmap = render(prefix) ?: return
        publish {
            if (current() && !released) {
                shownDigest = digest
                shownTransfer = transfer
                frame = bitmap
                start?.firstFrame(fromPrefix = true)
            }
        }
    }

    suspend fun reset() {
        transferId = null
        released = false
        if (shownDigest == null) return
        shownDigest = null
        shownTransfer = null
        publish { frame = null }
    }

    internal suspend fun follow(steps: Flow<FirstFrameStep>, liveTransfer: () -> Long) {
        steps.collect { step ->
            val id = step.view.transferId
            if (id != transferId) {
                val replaced = transferId != null
                transferId = id
                if (replaced) publish {
                    released = false
                    shownDigest = null
                    shownTransfer = null
                    frame = null
                }
            }
            step.prefix?.let { prefix -> paint(prefix, id) { liveTransfer() == id } }
        }
    }

    internal suspend fun settle(finalTransfer: Long) {
        if (shownDigest != null && shownTransfer != finalTransfer) reset()
    }

    fun release() {
        released = true
        frame = null
    }
}

suspend fun loadStreamedViewerGif(
    context: Context,
    location: String,
    source: SourceKey,
    current: Flow<Boolean>,
    poster: ViewerGifPoster,
    show: (StreamedViewerGif?) -> Unit,
): Movie? = loadStreamedGif(context, location, source, current, poster, show) { bytes -> Movie.decodeByteArray(bytes, 0, bytes.size) }

internal suspend fun <T : Any> loadStreamedGif(
    context: Context,
    location: String,
    source: SourceKey,
    current: Flow<Boolean>,
    poster: ViewerGifPoster,
    show: (StreamedViewerGif?) -> Unit,
    decode: (ByteArray) -> T?,
): T? {
    var decoded: T? = null
    try {
        decoded = streamViewerGif(context, location, source, current, poster, show, decode)
    } finally {
        if (decoded == null) {
            show(null)
            if (currentCoroutineContext().isActive) poster.reset()
        }
    }
    return decoded
}

private suspend fun <T : Any> streamViewerGif(
    context: Context,
    location: String,
    source: SourceKey,
    current: Flow<Boolean>,
    poster: ViewerGifPoster,
    show: (StreamedViewerGif?) -> Unit,
    decode: (ByteArray) -> T?,
): T? = coroutineScope {
    val pages = current.stateIn(this)
    openViewerGifStream(context, source, location, viewerGifPageRole(pages.value)) { stream ->
        poster.start?.attempt(stream.path)
        stream.timingFirstBytes(poster.start) { streamDecoded(stream, pages, poster, show, decode) }
    }.also { coroutineContext.cancelChildren() }
}

internal suspend fun <T : Any> streamDecoded(
    stream: ViewerGifStream,
    pages: StateFlow<Boolean>,
    poster: ViewerGifPoster,
    show: (StreamedViewerGif?) -> Unit,
    decode: (ByteArray) -> T?,
): T? = coroutineScope {
    val follow = launch(start = CoroutineStart.UNDISPATCHED) { followCurrentPage(stream, pages, poster.start) }
    val paint = stream.posterSteps()?.let { steps -> launch(Dispatchers.Default) { runCatchingPreservingCancellation { poster.follow(steps) { stream.transferId } } } }
    val ready = async {
        stream.awaitPlayable().also {
            paint?.cancelAndJoin()
            poster.settle(stream.transferId)
            poster.start?.loaded()
        }
    }
    try {
        playWhileDownloading(stream, pages, poster.start, show)
    } catch (_: GifDecodeException) {
        show(null)
        val playable = ready.await()
        withContext(Dispatchers.IO) { decode(playable.file.readBytes()) }.also { decoded ->
            if (decoded != null) poster.start?.decoder = MediaDecoder.MOVIE
        }
    } finally {
        paint?.cancel()
        follow.cancel()
    }
}

private suspend fun playWhileDownloading(
    stream: ViewerGifStream,
    pages: StateFlow<Boolean>,
    start: MediaStart?,
    show: (StreamedViewerGif?) -> Unit,
): Nothing {
    val policy = ViewerGifMotionStart.policy
    start?.motionStart = policy
    start?.decoder = MediaDecoder.STREAMING
    var transferId = stream.transferId
    while (true) {
        val gif = stream.streamed(transferId, policy)
        var shown = false
        transferId = combine(stream.views, pages, gif.failure) { view, current, failure ->
            if (failure != null) throw failure
            if (view.transferId != gif.transferId) return@combine view.transferId
            gif.offer(view, current)
            if (!shown && gif.timeline.value != null) {
                shown = true
                show(gif)
            }
            null
        }.flowOn(Dispatchers.IO).filterNotNull().first()
        show(null)
    }
}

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

private fun renderFirstGifFrame(prefix: ByteArray): ImageBitmap? {
    val movie = Movie.decodeByteArray(prefix, 0, prefix.size) ?: return null
    if (movie.width() <= 0 || movie.height() <= 0) return null
    val bitmap = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
    bitmap.eraseColor(android.graphics.Color.BLACK)
    movie.setTime(0)
    movie.draw(Canvas(bitmap), 0f, 0f)
    return bitmap.asImageBitmap()
}

internal class ViewerGifStream(private val lease: SpoolLease) {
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

    fun posterSteps(maxBytes: Int = VIEWER_GIF_FIRST_FRAME_MAX_BYTES): Flow<FirstFrameStep>? = if (complete) null else lease.firstGifFrameSteps(maxBytes)

    suspend fun awaitPlayable(): PreparedGifFile =
        withTimeoutOrNull(VIEWER_GIF_STREAM_TIMEOUT_MS) { lease.awaitPreparedGif() } ?: throw IOException("GIF download timed out")
}

internal suspend fun <T> openViewerGifStream(
    context: Context,
    source: SourceKey,
    location: String,
    role: AdmissionRole,
    block: suspend (ViewerGifStream) -> T,
): T = openViewerGif(context, source, location, role) { lease -> block(ViewerGifStream(lease)) }

internal const val VIEWER_GIF_FIRST_FRAME_MAX_BYTES = 16 * 1024 * 1024
private const val VIEWER_GIF_STREAM_TIMEOUT_MS = 120_000L
