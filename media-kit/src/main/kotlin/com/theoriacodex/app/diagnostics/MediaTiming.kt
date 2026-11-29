package com.theoriacodex.app.diagnostics

import java.time.Instant

enum class MediaKind { VIDEO, EPISODE, GIF, ANIMATED_WEBP, UGOIRA }

enum class MediaSurface { FEED, VIEWER, VERTICAL_READER }

enum class MediaContainer { MP4, WEBM, MPEG_TS, HLS, DASH, GIF, WEBP, ZIP, OTHER }

enum class MediaProtocol { HTTP, HTTP_1_1, HTTP_2, HTTP_3, LOCAL }

enum class MediaStartPath { NETWORK, CACHE, PREFETCH, QUEUED }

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
)

data class MediaDebugRef(val source: String, val post: String? = null)

class MediaTimingRecord internal constructor(val atEpochMs: Long, val event: MediaTimingEvent, val debug: MediaDebugRef?)

class MediaTimingLog(
    private val capacity: Int = MEDIA_TIMING_CAPACITY,
    private val debugEnabled: Boolean = debugDiagnosticsEnabled,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val records = arrayOfNulls<MediaTimingRecord>(capacity)
    private var next = 0
    private var size = 0
    @Volatile private var meteredCheck: (() -> Boolean)? = null

    fun useMeteredCheck(check: () -> Boolean) {
        meteredCheck = check
    }

    fun record(event: MediaTimingEvent, debug: () -> MediaDebugRef? = { null }) {
        val metered = event.metered ?: meteredCheck?.let { check -> runCatching(check).getOrNull() }
        val ref = if (debugDiagnosticsEnabled && debugEnabled) debug() else null
        val record = MediaTimingRecord(now(), if (metered == event.metered) event else event.copy(metered = metered), ref)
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
        record.debug?.let { ref -> "debugSource=${ref.source}" + ref.post?.let { " debugPost=$it" }.orEmpty() },
    )
    return "${Instant.ofEpochMilli(record.atEpochMs)} ${event.kind} ${event.surface} ${fields.joinToString(" ")}"
}

private const val MEDIA_TIMING_CAPACITY = 256
