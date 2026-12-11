package com.theoriacodex.app.diagnostics

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaTimingTest {
    @Test
    fun `the media timing log keeps only the newest events (ADR 0227)`() {
        val log = MediaTimingLog(capacity = 3)

        (1..5).forEach { index -> log.record(MediaTimingEvent(MediaKind.VIDEO, MediaSurface.FEED, firstFrameMs = index.toLong())) }

        assertEquals(listOf(3L, 4L, 5L), log.snapshot().map { it.event.firstFrameMs })
    }

    @Test
    fun `a media timing event has no field that can hold a source, post, address or file name (ADR 0227, 0265)`() {
        val allowed = setOf(Long::class.javaObjectType, Int::class.javaObjectType, Boolean::class.javaObjectType)
        val fields = MediaTimingEvent::class.java.declaredFields.filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }

        assertTrue(fields.isNotEmpty())
        fields.forEach { field ->
            assertTrue("${field.name} is ${field.type}", field.type.isPrimitive || field.type.isEnum || field.type in allowed)
        }
    }

    @Test
    fun `debug references reach the report only when debug diagnostics are on (ADR 0227)`() {
        val event = MediaTimingEvent(MediaKind.GIF, MediaSurface.VIEWER, firstFrameMs = 40L)
        val ref = { MediaDebugRef("gelbooru", "post-9137") }
        val release = MediaTimingLog(debugEnabled = false).apply { record(event, ref) }
        val debug = MediaTimingLog(debugEnabled = true).apply { record(event, ref) }

        assertNull(release.snapshot().single().debug)
        assertFalse(release.report(), "gelbooru" in release.report() || "post-9137" in release.report())
        assertTrue(debug.report(), "debugSource=gelbooru debugPost=post-9137" in debug.report())
    }

    @Test
    fun `a stall that is open when its follower is cancelled ends at the cancel, not at the later finish (ADR 0238)`() = runBlocking {
        var now = 1_000L
        val log = MediaTimingLog()
        val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, clock = { now }, log = log, trace = RecordingTrace())
        val follower = launch(start = CoroutineStart.UNDISPATCHED) {
            start.followStalls(flow {
                emit(false)
                emit(true)
                awaitCancellation()
            })
        }

        now = 1_400L
        follower.cancel()
        follower.join()
        now = 9_000L
        start.finish()

        val event = log.snapshot().single().event
        assertEquals(1, event.stallCount)
        assertEquals(400L, event.stallMs)
    }

    @Test
    fun `a start measures every milestone from the earliest demand and closes unreached trace slices as abandoned (ADR 0227)`() {
        var now = 1_000L
        val log = MediaTimingLog()
        val trace = RecordingTrace()
        val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, clock = { now }, log = log, trace = trace)
        start.demanded(atMs = 800L, resolvedAtMs = 900L)
        start.demanded(atMs = 950L, resolvedAtMs = 900L)

        now = 1_200L; start.loaded()
        now = 1_250L; start.firstFrame()
        now = 1_300L; start.stallStarted()
        now = 1_500L; start.stallEnded()
        now = 1_600L; start.stallStarted()
        now = 1_700L; start.finish()
        start.firstMotion()

        val event = log.snapshot().single().event
        assertEquals(100L, event.resolveMs)
        assertEquals(400L, event.loadedMs)
        assertEquals(450L, event.firstFrameMs)
        assertNull(event.firstMotionMs)
        assertEquals(2, event.stallCount)
        assertEquals(300L, event.stallMs)
        assertEquals(
            listOf(
                "begin TheoriaGifDemandToLoaded", "begin TheoriaGifDemandToFirstFrame", "begin TheoriaGifDemandToFirstMotion",
                "end TheoriaGifDemandToLoaded", "end TheoriaGifDemandToFirstFrame", "abandoned TheoriaGifDemandToFirstMotion",
            ),
            trace.calls,
        )
    }

    @Test
    fun `a failed attempt drops the ready time it reached and reopens its trace slice for the attempt that follows (ADR 0227)`() {
        var now = 0L
        val log = MediaTimingLog()
        val trace = RecordingTrace()
        val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, clock = { now }, log = log, trace = trace, demandedAtMs = 0L)

        now = 100L; start.loaded()
        assertTrue(start.hasLoaded)
        start.attemptFailed()
        assertFalse(start.hasLoaded)
        now = 300L; start.loaded()
        start.finish()

        assertEquals(300L, log.snapshot().single().event.loadedMs)
        assertEquals(
            listOf("end TheoriaGifDemandToLoaded", "begin TheoriaGifDemandToLoaded", "end TheoriaGifDemandToLoaded"),
            trace.calls.filter { it.endsWith("TheoriaGifDemandToLoaded") }.drop(1),
        )
    }

    @Test
    fun `a GIF shown by a renderer that cannot see motion closes its first-motion slice as unmeasured, not abandoned (ADR 0227)`() {
        val log = MediaTimingLog()
        val trace = RecordingTrace()
        val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, clock = { 300L }, log = log, trace = trace, demandedAtMs = 0L)

        start.loaded()
        start.firstFrame()
        start.firstMotionUnmeasured()
        start.firstMotion()
        start.finish()

        assertNull(log.snapshot().single().event.firstMotionMs)
        assertEquals(
            listOf(
                "begin TheoriaGifDemandToLoaded", "begin TheoriaGifDemandToFirstFrame", "begin TheoriaGifDemandToFirstMotion",
                "end TheoriaGifDemandToLoaded", "end TheoriaGifDemandToFirstFrame", "unmeasured TheoriaGifDemandToFirstMotion",
            ),
            trace.calls,
        )
    }

    @Test
    fun `a frame-indexed animation times its first frame from the first shown frame and its motion from the first different one (ADR 0227)`() {
        var now = 100L
        val log = MediaTimingLog()
        val start = MediaStart(MediaKind.UGOIRA, MediaSurface.VIEWER, clock = { now }, log = log, trace = RecordingTrace(), demandedAtMs = 0L)

        val watching = listOf(3 to 100L, 3 to 150L, 4 to 220L).map { (index, atMs) -> now = atMs; start.frameShown(index) }
        start.finish()

        assertEquals(listOf(true, true, false), watching)
        assertEquals(100L to 220L, log.snapshot().single().event.let { it.firstFrameMs to it.firstMotionMs })
    }

    @Test
    fun `a streamed GIF records its motion policy, decoder path and frontier stalls as numbers and enums (ADR 0227, 0238)`() {
        var now = 0L
        val log = MediaTimingLog()
        val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, clock = { now }, log = log, trace = RecordingTrace(), demandedAtMs = 0L)
        start.motionStart = MediaMotionStart.INSTANT
        start.decoder = MediaDecoder.STREAMING
        now = 300L
        start.firstFrame()
        now = 450L
        start.firstMotion()
        listOf(900L to 1_300L, 2_000L to 2_050L).forEach { (stalledAt, resumedAt) ->
            now = stalledAt
            start.stallStarted()
            now = resumedAt
            start.stallEnded()
        }
        start.finish()

        val record = log.snapshot().single()
        assertEquals(MediaMotionStart.INSTANT, record.event.motionStart)
        assertEquals(MediaDecoder.STREAMING, record.event.decoder)
        assertEquals(2 to 450L, record.event.stallCount to record.event.stallMs)
        assertEquals(450L, record.event.firstMotionMs)
        val line = log.report()
        listOf("firstMotion=450ms", "stalls=2/450ms", "motionStart=INSTANT", "decoder=STREAMING").forEach { assertTrue(line, it in line) }
    }

    @Test
    fun `a discarded start records nothing (ADR 0227)`() {
        val log = MediaTimingLog()
        MediaStart(MediaKind.ANIMATED_WEBP, MediaSurface.VIEWER, clock = { 0L }, log = log, trace = RecordingTrace()).run { discard(); finish() }

        assertTrue(log.snapshot().isEmpty())
    }

    @Test
    fun `a metered check fills the flag and a failing check leaves it unknown (ADR 0227)`() {
        val log = MediaTimingLog()
        log.record(MediaTimingEvent(MediaKind.VIDEO, MediaSurface.FEED))
        log.useMeteredCheck { true }
        log.record(MediaTimingEvent(MediaKind.VIDEO, MediaSurface.FEED))
        log.useMeteredCheck { error("no network service") }
        log.record(MediaTimingEvent(MediaKind.VIDEO, MediaSurface.FEED))
        log.useMeteredCheck { null }
        log.record(MediaTimingEvent(MediaKind.VIDEO, MediaSurface.FEED))

        assertEquals(listOf(null, true, null, null), log.snapshot().map { it.event.metered })
    }
}

internal class RecordingTrace : MediaTraceWriter {
    val calls = mutableListOf<String>()

    override fun begin(name: String, cookie: Int) {
        calls += "begin $name"
    }

    override fun end(name: String, cookie: Int) {
        calls += "end $name"
    }

    override fun endAbandoned(name: String, cookie: Int) {
        calls += "abandoned $name"
    }

    override fun endUnmeasured(name: String, cookie: Int) {
        calls += "unmeasured $name"
    }
}
