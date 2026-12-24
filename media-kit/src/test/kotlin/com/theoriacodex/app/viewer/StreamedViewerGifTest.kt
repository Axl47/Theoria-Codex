package com.theoriacodex.app.viewer

import com.theoriacodex.app.media.gif.FixtureFrame
import com.theoriacodex.app.media.gif.FixtureGif
import com.theoriacodex.app.media.gif.FrameOptions
import com.theoriacodex.app.media.gif.GifDecodeException
import com.theoriacodex.app.media.gif.GifLimits
import com.theoriacodex.app.media.gif.decodeAll
import com.theoriacodex.app.media.gif.randomGif
import com.theoriacodex.app.media.spool.SpoolOutcome
import java.io.IOException
import kotlin.random.Random
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors
import java.util.concurrent.CountDownLatch
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamedViewerGifTest {
    private val bytes = randomGif(41, 24, 18, 16, 16, FrameOptions(transparency = true, disposals = listOf(0, 1, 2, 3))).encode()
    private val played = decodeAll(bytes)
    private val spool = FakeSpool(bytes)

    @Test
    fun `frames become playable as their bytes arrive, none past the last arrived one is drawn, and the rest follow when they arrive (ADR 0238)`() {
        val gif = spool.gif()
        val half = endOfFrame(7)
        spool.arrive(half)
        gif.offer(spool.view, current = true)
        val timeline = checkNotNull(gif.timeline.value)
        assertEquals(8, timeline.frames.frameCount)
        assertFrame(gif, 7)
        assertNull(gif.decodeFrame(8))

        spool.arrive(bytes.size.toLong(), SpoolOutcome.Complete)
        gif.offer(spool.view, current = true)
        val complete = checkNotNull(gif.timeline.value)
        assertTrue(complete.complete)
        assertFalse(complete.waiting(complete.durationMs - 1, playing = true))
        (8 until played.size).forEach { assertFrame(gif, it) }
    }

    @Test
    fun `releasing the player at any moment among offers and draws, on any thread, ends drawing for good (ADR 0238)`() {
        val random = Random(746)
        val frameDrawers = Executors.newSingleThreadExecutor()
        try {
            repeat(RELEASE_ROUNDS) {
                val source = FakeSpool(bytes)
                val gif = source.gif()
                val duringADraw = random.nextBoolean()
                source.arrive(if (duringADraw) bytes.size.toLong() else random.nextLong(1L, bytes.size + 1L))
                gif.offer(source.view, current = true)
                val frames = IntArray(DRAWS) { random.nextInt(played.size) }
                val releaseAfter = random.nextInt(DRAWS)
                val reading = CountDownLatch(1)
                val released = CountDownLatch(1)
                if (duringADraw) source.onRead = { reading.countDown(); released.await() }
                val draws = frameDrawers.submit {
                    frames.forEachIndexed { draw, frame ->
                        val pixels = gif.decodeFrame(frame)
                        if (pixels != null) assertArrayEquals("frame $frame", played[frame].pixels, pixels)
                        if (!duringADraw && draw == releaseAfter) gif.release()
                    }
                }
                if (duringADraw) {
                    assertTrue(reading.await(DRAW_TIMEOUT_S, TimeUnit.SECONDS))
                    gif.release()
                    released.countDown()
                }
                draws.get(DRAW_TIMEOUT_S, TimeUnit.SECONDS)
                source.onRead = {}
                source.arrive(bytes.size.toLong(), SpoolOutcome.Complete)
                gif.offer(source.view, current = true)
                played.indices.forEach { assertNull(gif.decodeFrame(it)) }
            }
        } finally {
            frameDrawers.shutdownNow()
        }
    }

    @Test
    fun `at the end of the file playback loops to frame 1 from the spool without a gap, and seeks reach any frame (ADR 0169, 0238)`() {
        val gif = spool.gif(GifLimits(maxSnapshotBytes = 24L * 18 * 4 * 3))
        spool.arrive(bytes.size.toLong(), SpoolOutcome.Complete)
        gif.offer(spool.view, current = true)
        assertTrue(checkNotNull(gif.timeline.value).moving)
        played.indices.forEach { assertFrame(gif, it) }
        played.indices.forEach { assertFrame(gif, it) }
        listOf(12, 3, 15, 0, 9, 9, 1).forEach { assertFrame(gif, it) }
    }

    @Test
    fun `while downloading a seek reaches every arrived frame and stops at the frontier (ADR 0169, 0238)`() {
        val gif = spool.gif()
        spool.arrive(endOfFrame(9))
        gif.offer(spool.view, current = true)
        val timeline = checkNotNull(gif.timeline.value)
        listOf(9, 2, 6, 0, 9).forEach { assertFrame(gif, it) }
        assertEquals(9, gif.frameAt(Long.MAX_VALUE))
        assertEquals(timeline.durationMs, timeline.frames.frameEndMs(9))
    }

    @Test
    fun `after motion starts, playback held at the frontier resumes only on a fresh 1,5 s lead or at the end of the file (ADR 0238)`() {
        val steady = steadyGif(STEADY_FRAMES)
        val source = FakeSpool(steady)
        val gif = source.gif()
        fun arriveThrough(frame: Int, outcome: SpoolOutcome? = null): ViewerGifTimeline {
            source.arrive(if (outcome == null) endOfFrame(frame, steady) else steady.size.toLong(), outcome)
            gif.offer(source.view, current = true)
            return checkNotNull(gif.timeline.value)
        }

        assertEquals(1_500L, arriveThrough(5).playableUntilMs)
        assertEquals(GifMotionRule.LEAD, gif.motionOpening?.rule)
        val held = arriveThrough(7)
        assertEquals(2_000L, held.durationMs)
        assertEquals(1_500L, held.playableUntilMs)
        assertTrue(held.stalled(1_499L, playing = true) && held.waiting(1_499L, playing = true))
        assertFalse(held.waiting(1_498L, playing = true) || held.waiting(1_499L, playing = false))
        val beforeEnd = arriveThrough(10)
        assertEquals(1_500L, beforeEnd.playableUntilMs)
        assertTrue(beforeEnd.playableUntilMs < beforeEnd.durationMs)
        assertEquals(3_000L, arriveThrough(11, SpoolOutcome.Complete).playableUntilMs)
    }

    @Test
    fun `a download that starts fast and then collapses holds until 1,5 s more has arrived, instead of stepping on with each arrival (ADR 0238)`() {
        val steady = steadyGif(COLLAPSING_FRAMES)
        val source = FakeSpool(steady)
        val gif = source.gif()
        fun arriveAt(ms: Long, frame: Int): ViewerGifTimeline {
            source.now = ms
            source.arrive(endOfFrame(frame, steady))
            gif.offer(source.view, current = true)
            return checkNotNull(gif.timeline.value)
        }

        arriveAt(0L, 0)
        val opened = arriveAt(GIF_MOTION_RATE_WINDOW_MS, 4)
        assertEquals(GifMotionRule.PACE, gif.motionOpening?.rule)
        val frontier = opened.playableUntilMs
        gif.playheadMs = frontier - 1

        (5..9).forEach { frame -> assertEquals("frame $frame", frontier, arriveAt(1_000L + frame, frame).playableUntilMs) }
        assertEquals(frontier + GIF_MOTION_LEAD_MS, arriveAt(1_010L, 10).playableUntilMs)
        assertEquals("on pace and not held", frontier + GIF_MOTION_LEAD_MS + STEADY_DELAY_CS * 10, arriveAt(1_011L, 11).playableUntilMs)
    }

    @Test
    fun `a seek past the frontier to the last arrived frame waits for 1,5 s beyond where it landed (ADR 0238)`() {
        val steady = steadyGif(COLLAPSING_FRAMES)
        val source = FakeSpool(steady)
        val gif = source.gif()
        fun arriveThrough(frame: Int): Long {
            source.arrive(endOfFrame(frame, steady))
            gif.offer(source.view, current = true)
            return checkNotNull(gif.timeline.value).playableUntilMs
        }
        assertEquals(GIF_MOTION_LEAD_MS, arriveThrough(5))
        assertEquals(GIF_MOTION_LEAD_MS, arriveThrough(10))
        gif.playheadMs = 2_749L

        assertEquals(GIF_MOTION_LEAD_MS, arriveThrough(15))
        assertEquals(4_250L, arriveThrough(16))
    }

    @Test
    fun `playback waits inside frame 1 until motion starts, which counts as loading but not as a stall (ADR 0238)`() {
        val gif = spool.gif()
        spool.arrive(endOfFrame(3))
        gif.offer(spool.view, current = true)
        val held = checkNotNull(gif.timeline.value)
        assertFalse(held.moving)
        assertEquals(held.frames.frameEndMs(0), held.playableUntilMs)
        assertEquals(0, gif.frameAt(held.playableUntilMs - 1))
        assertTrue(held.waiting(0L, playing = true))
        assertFalse(held.stalled(held.playableUntilMs - 1, playing = true))

        spool.arrive(bytes.size.toLong(), SpoolOutcome.Complete)
        gif.offer(spool.view, current = true)
        assertTrue(checkNotNull(gif.timeline.value).moving)
    }

    @Test
    fun `a page that is not shown indexes only frame 1, publishes nothing before frame 1 has arrived, and is partial only while its file is downloading (ADR 0238)`() {
        val gif = spool.gif()
        spool.arrive(endOfFrame(0) - 1)
        gif.offer(spool.view, current = false)
        assertNull(gif.timeline.value)
        spool.arrive(endOfFrame(0))
        gif.offer(spool.view, current = false)
        assertTrue(gif.partial)

        spool.arrive(bytes.size.toLong(), SpoolOutcome.Complete)
        gif.offer(spool.view, current = false)
        val timeline = checkNotNull(gif.timeline.value)
        assertEquals(24, timeline.width)
        assertEquals(1, timeline.frames.frameCount)
        assertFalse(timeline.complete)
        assertFalse(gif.partial)
        assertEquals(timeline.frames.frameEndMs(0), timeline.playableUntilMs)
        assertFrame(gif, 0)
    }

    @Test
    fun `a player whose download was replaced by a completed version is still partial, so a first frame it shows before the switch is seen keeps the prefix flag (ADR 0227, 0238)`() {
        val gif = spool.gif()
        spool.arrive(endOfFrame(0))
        gif.offer(spool.view, current = false)
        assertTrue(gif.partial)

        spool.restart()
        spool.arrive(bytes.size.toLong(), SpoolOutcome.Complete)

        assertTrue(spool.view.transferId != gif.transferId && spool.view.outcome == SpoolOutcome.Complete)
        assertTrue(gif.partial)
    }

    @Test
    fun `bytes of a newer transfer are never mixed into an older transfer's decoder (ADR 0238)`() {
        val gif = spool.gif()
        spool.arrive(endOfFrame(4))
        gif.offer(spool.view, current = true)
        assertFrame(gif, 2)

        spool.restart()
        spool.arrive(bytes.size.toLong(), SpoolOutcome.Complete)
        gif.offer(spool.view, current = true)

        assertEquals(5, checkNotNull(gif.timeline.value).frames.frameCount)
        assertNull(gif.decodeFrame(3))
        assertNull(gif.failure.value)
    }

    @Test
    fun `a decode error is reported once and the decoder is not used again (ADR 0231, 0238)`() {
        val corrupt = bytes.copyOf().also { it[endOfFrame(1).toInt()] = UNKNOWN_BLOCK }
        val broken = FakeSpool(corrupt)
        val gif = broken.gif()
        broken.arrive(corrupt.size.toLong(), SpoolOutcome.Complete)
        gif.offer(broken.view, current = false)
        assertNotNull(gif.decodeFrame(0))
        assertNotNull(gif.decodeFrame(1))

        assertNull(gif.decodeFrame(2))

        assertEquals(GifDecodeException.Reason.CORRUPT, (gif.failure.value as GifDecodeException).reason)
        assertNull(gif.decodeFrame(0))
    }

    @Test
    fun `a file that can no longer be read stops the decoder and reports the failure (ADR 0238)`() {
        val gif = spool.gif()
        spool.arrive(endOfFrame(1))
        gif.offer(spool.view, current = true)
        assertFrame(gif, 0)
        spool.arrive(bytes.size.toLong(), SpoolOutcome.Complete)
        gif.offer(spool.view, current = true)

        spool.unreadable = true

        assertNull(gif.decodeFrame(played.lastIndex))
        assertTrue(gif.failure.value is IOException)
        assertNull(gif.decodeFrame(0))
    }

    private fun steadyGif(frames: Int): ByteArray = FixtureGif(
        8, 8,
        List(frames) { index -> FixtureFrame(0, 0, 8, 8, ByteArray(64) { (index % 4).toByte() }, delayCentiseconds = STEADY_DELAY_CS) },
        globalPalette = IntArray(4) { it * 0x404040 },
    ).encode()

    private fun assertFrame(gif: StreamedViewerGif, frame: Int) {
        assertArrayEquals("frame $frame", played[frame].pixels, checkNotNull(gif.decodeFrame(frame)) { "frame $frame was not decoded" })
    }

    private fun endOfFrame(frame: Int, data: ByteArray = bytes): Long {
        val probe = FakeSpool(data)
        val gif = probe.gif()
        var available = 0L
        while ((gif.timeline.value?.frames?.frameCount ?: 0) <= frame) {
            available += 1
            probe.arrive(available)
            gif.offer(probe.view, current = true)
        }
        return available
    }

    private companion object {
        const val RELEASE_ROUNDS = 200
        const val DRAWS = 24
        const val DRAW_TIMEOUT_S = 10L
        const val STEADY_FRAMES = 12
        const val COLLAPSING_FRAMES = 40
        const val STEADY_DELAY_CS = 25
        const val UNKNOWN_BLOCK: Byte = 0x55
    }
}
