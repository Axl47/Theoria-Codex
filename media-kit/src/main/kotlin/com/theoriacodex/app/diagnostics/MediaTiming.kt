package com.theoriacodex.app.diagnostics

import java.time.Instant

enum class MediaKind { VIDEO, EPISODE, GIF, ANIMATED_WEBP, UGOIRA }

enum class MediaSurface { FEED, VIEWER, VERTICAL_READER }

enum class MediaContainer { MP4, WEBM, MPEG_TS, HLS, DASH, GIF, WEBP, ZIP, OTHER }

enum class MediaProtocol { HTTP, HTTP_1_1, HTTP_2, HTTP_3, LOCAL }

enum class MediaStartPath { NETWORK, WARM_CONNECTION, CACHE, PREFETCH, QUEUED, JOINED }

enum class MediaMotionStart { ADAPTIVE_GATE, PACE_ONLY, INSTANT }

enum class MediaDecoder { STREAMING, MOVIE, COIL }

enum class MediaStreamRejection { BEFORE_FIRST_FRAME, AFTER_FIRST_FRAME }

enum class MediaFailure { CONNECTION, TIMEOUT, HTTP_STATUS, IO, PARSE, DECODE, DRM, OTHER }

data class MediaTimingEvent(
    val kind: MediaKind,
    val surface: MediaSurface,
    val container: MediaContainer? = null,
    val protocol: MediaProtocol? = null,
    val path: MediaStartPath? = null,
    val mediaDurationMs: Long? = null,
    val byteSize: Long? = null,
    val bytesLoaded: Long? = null,
    val resolveMs: Long? = null,
    val firstByteMs: Long? = null,
    val loadedMs: Long? = null,
    val firstFrameMs: Long? = null,
    val firstMotionMs: Long? = null,
    val stallCount: Int = 0,
    val stallMs: Long = 0L,
    val failure: MediaFailure? = null,
    val metered: Boolean? = null,
    val promoted: Boolean? = null,
    val prefixFrame: Boolean? = null,
    val motionStart: MediaMotionStart? = null,
    val decoder: MediaDecoder? = null,
    val streamRejection: MediaStreamRejection? = null,
    val responseStatus: Int? = null,
    val responseType: MediaResponseType? = null,
    val responseBody: MediaBodyKind? = null,
)

data class MediaDebugRef(val source: String, val post: String? = null)

val noMediaDebugRef: () -> MediaDebugRef? = { null }

inline fun mediaDebugRef(crossinline ref: () -> MediaDebugRef): () -> MediaDebugRef? =
    if (debugDiagnosticsEnabled) { { ref() } } else noMediaDebugRef

class MediaTimingRecord internal constructor(val atEpochMs: Long, val event: MediaTimingEvent) {
    var debug: MediaDebugRef? = null
        internal set
}

class MediaTimingLog(
    private val capacity: Int = MEDIA_TIMING_CAPACITY,
    private val debugEnabled: Boolean = debugDiagnosticsEnabled,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val records = arrayOfNulls<MediaTimingRecord>(capacity)
    private var next = 0
    private var size = 0
    @Volatile private var meteredCheck: (() -> Boolean?)? = null

    fun useMeteredCheck(check: () -> Boolean?) {
        meteredCheck = check
    }

    fun record(event: MediaTimingEvent, debug: () -> MediaDebugRef? = { null }) {
        val metered = event.metered ?: meteredCheck?.let { check -> runCatching(check).getOrNull() }
        val record = MediaTimingRecord(now(), if (metered == event.metered) event else event.copy(metered = metered))
        if (debugDiagnosticsEnabled && debugEnabled) record.debug = debug()
        synchronized(records) {
            records[next] = record
            next = (next + 1) % capacity
            size = minOf(size + 1, capacity)
        }
    }

    fun snapshot(): List<MediaTimingRecord> = synchronized(records) {
        List(size) { index -> checkNotNull(records[(next - size + index + capacity) % capacity]) }
    }

    fun report(): String = snapshot().joinToString("\n", transform = ::reportLine).ifBlank { "None recorded." }
}

object MediaTimings {
    val log = MediaTimingLog()
}

private fun reportLine(record: MediaTimingRecord): String {
    val event = record.event
    val fields = listOfNotNull(
        event.container?.let { "container=$it" },
        event.protocol?.let { "protocol=$it" },
        event.path?.let { "path=$it" },
        event.mediaDurationMs?.let { "length=${it}ms" },
        event.byteSize?.let { "size=$it" },
        event.bytesLoaded?.let { "loaded=$it" },
        event.resolveMs?.let { "resolve=${it}ms" },
        event.firstByteMs?.let { "firstByte=${it}ms" },
        event.loadedMs?.let { "ready=${it}ms" },
        "firstFrame=" + (event.firstFrameMs?.let { "${it}ms" } ?: "none"),
        event.firstMotionMs?.let { "firstMotion=${it}ms" },
        "stalls=${event.stallCount}/${event.stallMs}ms",
        event.failure?.let { "failure=$it" },
        event.metered?.let { "metered=$it" },
        event.promoted?.let { "promoted=$it" },
        event.prefixFrame?.let { "prefixFrame=$it" },
        event.motionStart?.let { "motionStart=$it" },
        event.decoder?.let { "decoder=$it" },
        event.streamRejection?.let { "streamRejection=$it" },
        event.responseStatus?.let { "status=$it" },
        event.responseType?.let { "contentType=$it" },
        event.responseBody?.let { "body=$it" },
        if (debugDiagnosticsEnabled) record.debug?.let { ref -> "debugSource=${ref.source}" + ref.post?.let { " debugPost=$it" }.orEmpty() } else null,
    )
    return "${Instant.ofEpochMilli(record.atEpochMs)} ${event.kind} ${event.surface} ${fields.joinToString(" ")}"
}

private const val MEDIA_TIMING_CAPACITY = 256
