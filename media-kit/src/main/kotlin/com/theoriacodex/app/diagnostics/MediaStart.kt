package com.theoriacodex.app.diagnostics

import android.os.SystemClock
import com.theoriacodex.app.viewer.AndroidMediaTraceWriter
import com.theoriacodex.app.viewer.mediaStartSlices
import java.util.concurrent.atomic.AtomicInteger

interface MediaTraceWriter {
    fun begin(name: String, cookie: Int)
    fun end(name: String, cookie: Int)
    fun endAbandoned(name: String, cookie: Int)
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
    var container: MediaContainer? = null
    var protocol: MediaProtocol? = null
    var path: MediaStartPath? = null
    var byteSize: Long? = null
    var mediaDurationMs: Long? = null

    init {
        listOfNotNull(slices.loaded, slices.firstFrame, slices.firstMotion).forEach { trace.begin(it, cookie) }
    }

    val hasFirstFrame: Boolean @Synchronized get() = firstFrameAt != null

    @Synchronized
    fun demanded(
        atMs: Long,
        resolvedAtMs: Long? = null,
        kind: MediaKind = this.kind,
        path: MediaStartPath? = this.path,
        debug: () -> MediaDebugRef? = this.debug,
    ) {
        if (finished) return
        demandedAt = minOf(atMs, demandedAt)
        resolvedAt = resolvedAtMs
        this.kind = kind
        this.path = path
        this.debug = debug
    }

    @Synchronized
    fun resolved(atMs: Long = clock()) {
        if (resolvedAt == null) resolvedAt = atMs
    }

    @Synchronized
    fun firstByte(atMs: Long = clock()) {
        if (firstByteAt == null) firstByteAt = atMs
    }

    @Synchronized
    fun addBytes(count: Long) {
        if (count > 0) bytesLoaded = (bytesLoaded ?: 0L) + count
    }

    @Synchronized
    fun loaded(atMs: Long = clock()) {
        if (finished || loadedAt != null) return
        loadedAt = atMs
        slices.loaded?.let { trace.end(it, cookie) }
    }

    @Synchronized
    fun firstFrame(atMs: Long = clock()) {
        if (finished || firstFrameAt != null) return
        firstFrameAt = atMs
        slices.firstFrame?.let { trace.end(it, cookie) }
    }

    @Synchronized
    fun firstMotion(atMs: Long = clock()) {
        val frameAt = firstFrameAt ?: return
        if (finished || firstMotionAt != null) return
        firstMotionAt = maxOf(atMs, frameAt)
        slices.firstMotion?.let { trace.end(it, cookie) }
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

    @Synchronized
    fun finish(failure: MediaFailure? = null, atMs: Long = clock()) {
        if (finished) return
        stallEnded(atMs)
        finished = true
        listOf(slices.loaded to loadedAt, slices.firstFrame to firstFrameAt, slices.firstMotion to firstMotionAt)
            .forEach { (slice, reachedAt) -> if (slice != null && reachedAt == null) trace.endAbandoned(slice, cookie) }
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
            ),
            debug,
        )
    }

    private companion object {
        val nextCookie = AtomicInteger(0)
    }
}
