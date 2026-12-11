package com.theoriacodex.app.diagnostics

import android.os.SystemClock
import com.theoriacodex.app.viewer.AndroidMediaTraceWriter
import com.theoriacodex.app.viewer.mediaStartSlices
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged

interface MediaTraceWriter {
    fun begin(name: String, cookie: Int)
    fun end(name: String, cookie: Int)
    fun endAbandoned(name: String, cookie: Int)
    fun endUnmeasured(name: String, cookie: Int)
}

class MediaStartSlices(val loaded: String? = null, val firstFrame: String? = null, val firstMotion: String? = null)

class MediaStart(
    private var kind: MediaKind,
    private val surface: MediaSurface,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val log: MediaTimingLog = MediaTimings.log,
    private val trace: MediaTraceWriter = AndroidMediaTraceWriter,
    private var debug: () -> MediaDebugRef? = { null },
    demandedAtMs: Long = clock(),
) {
    private val slices = mediaStartSlices(kind, surface)
    private val cookie = nextCookie.incrementAndGet()
    private var demandedAt = demandedAtMs
    private var resolvedAt: Long? = null
    private var firstByteAt: Long? = null
    private var loadedAt: Long? = null
    private var firstFrameAt: Long? = null
    private var firstMotionAt: Long? = null
    private var stallStartedAt: Long? = null
    private var stallCount = 0
    private var stallMs = 0L
    private var bytesLoaded: Long? = null
    private var finished = false
    private var motionUnmeasured = false
    private var firstShownFrame: Int? = null
    private var protocol: MediaProtocol? = null
    var container: MediaContainer? = null
    var path: MediaStartPath? = null
        @Synchronized get
        @Synchronized set
    var byteSize: Long? = null
    var mediaDurationMs: Long? = null
    var promoted: Boolean? = null
        @Synchronized get
        @Synchronized set
    private var prefixFrame: Boolean? = null
    var motionStart: MediaMotionStart? = null
        @Synchronized get
        @Synchronized set
    var decoder: MediaDecoder? = null
        @Synchronized get
        @Synchronized set
    var streamRejection: MediaStreamRejection? = null
        @Synchronized get
        @Synchronized set

    private var response = MediaResponse()

    init {
        listOfNotNull(slices.loaded, slices.firstFrame, slices.firstMotion).forEach { trace.begin(it, cookie) }
    }

    val hasFirstFrame: Boolean @Synchronized get() = firstFrameAt != null

    val hasFirstByte: Boolean @Synchronized get() = firstByteAt != null

    val hasLoaded: Boolean @Synchronized get() = loadedAt != null

    val mediaKind: MediaKind @Synchronized get() = kind

    @Synchronized
    fun demanded(
        atMs: Long? = null,
        resolvedAtMs: Long? = null,
        kind: MediaKind = this.kind,
        path: MediaStartPath? = null,
        debug: () -> MediaDebugRef? = this.debug,
    ) {
        if (finished) return
        this.kind = kind
        this.debug = debug
        if (this.path == MediaStartPath.QUEUED) return
        atMs?.let { demandedAt = minOf(it, demandedAt) }
        resolvedAtMs?.let { resolvedAt = it }
        path?.let { this.path = it }
    }

    @Synchronized
    fun transferStarted(path: MediaStartPath?, protocol: MediaProtocol?, atMs: Long = clock()) {
        if (finished) return
        if (protocol != null && (this.protocol == null || this.protocol == MediaProtocol.HTTP)) this.protocol = protocol
        if (this.path == MediaStartPath.QUEUED || firstByteAt != null) return
        firstByteAt = atMs
        if (this.path == null) this.path = path
    }

    @Synchronized
    fun responseHeadSeen(status: Int?, mediaType: String?) {
        if (!finished) response = response.copy(status = status, mediaType = mediaType)
    }

    @Synchronized
    fun responseBodySeen(kind: MediaBodyKind) {
        if (!finished) response = response.copy(body = kind)
    }

    val responseSeen: MediaResponse @Synchronized get() = response

    @Synchronized
    fun attempt(path: MediaStartPath?) {
        if (finished) return
        firstByteAt = null
        this.path = path
    }

    @Synchronized
    fun attemptFailed() {
        if (finished || loadedAt == null) return
        loadedAt = null
        slices.loaded?.let { trace.begin(it, cookie) }
    }

    @Synchronized
    fun noteProtocol(value: MediaProtocol) {
        if (protocol == null) protocol = value
    }

    @Synchronized
    fun addBytes(count: Long) {
        if (count > 0) bytesLoaded = (bytesLoaded ?: 0L) + count
    }

    fun now(): Long = clock()

    @Synchronized
    fun loaded(atMs: Long = clock()) {
        if (finished || loadedAt != null) return
        loadedAt = atMs
        slices.loaded?.let { trace.end(it, cookie) }
    }

    @Synchronized
    fun loadedThrough(path: MediaStartPath, atMs: Long = clock()) {
        if (finished || loadedAt != null) return
        attempt(path)
        loaded(atMs)
    }

    @Synchronized
    fun firstFrame(atMs: Long = clock(), fromPrefix: Boolean = false) {
        if (finished || firstFrameAt != null) return
        firstFrameAt = atMs
        if (fromPrefix) prefixFrame = true
        slices.firstFrame?.let { trace.end(it, cookie) }
    }

    @Synchronized
    fun firstMotion(atMs: Long = clock()) {
        val frameAt = firstFrameAt ?: return
        if (finished || firstMotionAt != null || motionUnmeasured) return
        firstMotionAt = maxOf(atMs, frameAt)
        slices.firstMotion?.let { trace.end(it, cookie) }
    }

    @Synchronized
    fun firstMotionUnmeasured() {
        if (finished || firstMotionAt != null || motionUnmeasured) return
        motionUnmeasured = true
        slices.firstMotion?.let { trace.endUnmeasured(it, cookie) }
    }

    @Synchronized
    fun frameShown(index: Int, atMs: Long = clock(), fromPrefix: Boolean = false): Boolean {
        val first = firstShownFrame
        if (first == null) {
            firstShownFrame = index
            firstFrame(atMs, fromPrefix)
        } else if (index != first) {
            firstMotion(atMs)
        }
        return !finished && firstMotionAt == null && !motionUnmeasured
    }

    @Synchronized
    fun stallStarted(atMs: Long = clock()) {
        if (finished || stallStartedAt != null) return
        stallStartedAt = atMs
        stallCount += 1
    }

    @Synchronized
    fun stallEnded(atMs: Long = clock()) {
        val startedAt = stallStartedAt ?: return
        stallMs += (atMs - startedAt).coerceAtLeast(0L)
        stallStartedAt = null
    }

    suspend fun followStalls(stalled: Flow<Boolean>) {
        try {
            stalled.distinctUntilChanged().collect { if (it) stallStarted() else stallEnded() }
        } finally {
            stallEnded()
        }
    }

    @Synchronized
    fun discard() {
        if (finished) return
        finished = true
        listOfNotNull(slices.loaded, slices.firstFrame, slices.firstMotion).forEach { trace.endUnmeasured(it, cookie) }
    }

    @Synchronized
    fun finish(failure: MediaFailure? = null, atMs: Long = clock()) {
        if (finished) return
        stallEnded(atMs)
        finished = true
        listOf(slices.loaded to loadedAt, slices.firstFrame to firstFrameAt, slices.firstMotion.takeUnless { motionUnmeasured } to firstMotionAt)
            .forEach { (slice, reachedAt) -> if (slice != null && reachedAt == null) trace.endAbandoned(slice, cookie) }
        val rejected = response.takeIf { failure.readsTheResponse() }
        log.record(
            MediaTimingEvent(
                kind = kind,
                surface = surface,
                container = container,
                protocol = protocol,
                path = path,
                mediaDurationMs = mediaDurationMs,
                byteSize = byteSize,
                bytesLoaded = bytesLoaded,
                resolveMs = resolvedAt?.let { it - demandedAt },
                firstByteMs = firstByteAt?.let { it - demandedAt },
                loadedMs = loadedAt?.let { it - demandedAt },
                firstFrameMs = firstFrameAt?.let { it - demandedAt },
                firstMotionMs = firstMotionAt?.let { it - demandedAt },
                stallCount = stallCount,
                stallMs = stallMs,
                failure = failure,
                promoted = promoted,
                prefixFrame = prefixFrame,
                motionStart = motionStart,
                decoder = decoder,
                streamRejection = streamRejection,
                responseStatus = rejected?.status,
                responseType = rejected?.type,
                responseBody = rejected?.body,
            ),
            debug,
        )
    }

    private companion object {
        val nextCookie = AtomicInteger(0)
    }
}
