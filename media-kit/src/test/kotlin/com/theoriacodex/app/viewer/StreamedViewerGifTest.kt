package com.theoriacodex.app.viewer

import com.theoriacodex.app.diagnostics.MediaMotionStart
import com.theoriacodex.app.media.gif.FixtureFrame
import com.theoriacodex.app.media.gif.FixtureGif
import com.theoriacodex.app.media.gif.FrameOptions
import com.theoriacodex.app.media.gif.GifDecodeException
import com.theoriacodex.app.media.gif.GifLimits
import com.theoriacodex.app.media.gif.decodeAll
import com.theoriacodex.app.media.gif.randomGif
import com.theoriacodex.app.media.spool.SpoolOutcome
import java.io.IOException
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
    fun `frames become playable as their bytes arrive, playback holds at the last arrived frame and resumes when more arrives (ADR 0238)`() {
        val gif = spool.gif(MediaMotionStart.INSTANT)
        val half = endOfFrame(7)
        spool.arrive(half)
        gif.offer(spool.view, current = true)
        val timeline = checkNotNull(gif.timeline.value)
        assertEquals(8, timeline.frames.frameCount)
        assertTrue(timeline.moving)
        assertEquals(timeline.durationMs, timeline.playableUntilMs)
        assertFrame(gif, 7)
        assertNull(gif.decodeFrame(8))
        assertTrue(timeline.stalled(timeline.playableUntilMs - 1, playing = true))
        assertFalse(timeline.stalled(timeline.playableUntilMs - 1, playing = false))

        spool.arrive(bytes.size.toLong(), SpoolOutcome.Complete)
        gif.offer(spool.view, current = true)
        val complete = checkNotNull(gif.timeline.value)
        assertTrue(complete.complete)
        assertFalse(complete.stalled(complete.durationMs - 1, playing = true))
        (8 until played.size).forEach { assertFrame(gif, it) }
    }

    @Test
    fun `at the end of the file playback loops to frame 1 from the spool without a gap, and seeks reach any frame (ADR 0169, 0238)`() {
        val gif = spool.gif(MediaMotionStart.ADAPTIVE_GATE, GifLimits(maxSnapshotBytes = 24L * 18 * 4 * 3))
        spool.arrive(bytes.size.toLong(), SpoolOutcome.Complete)
        gif.offer(spool.view, current = true)
        assertTrue(checkNotNull(gif.timeline.value).moving)
        played.indices.forEach { assertFrame(gif, it) }
        played.indices.forEach { assertFrame(gif, it) }
        listOf(12, 3, 15, 0, 9, 9, 1).forEach { assertFrame(gif, it) }
    }

    @Test
    fun `while downloading a seek reaches every arrived frame and stops at the frontier (ADR 0169, 0238)`() {
        val gif = spool.gif(MediaMotionStart.INSTANT)
        spool.arrive(endOfFrame(9))
        gif.offer(spool.view, current = true)
        val timeline = checkNotNull(gif.timeline.value)
        listOf(9, 2, 6, 0, 9).forEach { assertFrame(gif, it) }
        assertEquals(9, gif.frameAt(Long.MAX_VALUE))
        assertEquals(timeline.durationMs, timeline.frames.frameEndMs(9))
    }

    @Test
    fun `after the adaptive gate opens, playback held at the frontier resumes only on a fresh 1,5 s lead or at the end of the file (ADR 0238)`() {
        val steady = FixtureGif(
            8, 8,
            List(STEADY_FRAMES) { index -> FixtureFrame(0, 0, 8, 8, ByteArray(64) { (index % 4).toByte() }, delayCentiseconds = STEADY_DELAY_CS) },
            globalPalette = IntArray(4) { it * 0x404040 },
        ).encode()
        val source = FakeSpool(steady)
        val gif = source.gif(MediaMotionStart.ADAPTIVE_GATE)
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
        assertTrue(held.stalled(1_499L, playing = true))
        val beforeEnd = arriveThrough(10)
        assertEquals(1_500L, beforeEnd.playableUntilMs)
        assertTrue(beforeEnd.playableUntilMs < beforeEnd.durationMs)
        assertEquals(3_000L, arriveThrough(11, SpoolOutcome.Complete).playableUntilMs)
    }

    @Test
    fun `the adaptive gate holds playback inside frame 1 until it opens, and stays open (ADR 0238)`() {
        val gif = spool.gif(MediaMotionStart.ADAPTIVE_GATE)
        spool.arrive(endOfFrame(3))
        gif.offer(spool.view, current = true)
        val held = checkNotNull(gif.timeline.value)
        assertFalse(held.moving)
        assertEquals(held.frames.frameEndMs(0), held.playableUntilMs)
        assertEquals(0, gif.frameAt(held.playableUntilMs - 1))
        assertFalse(held.stalled(held.playableUntilMs - 1, playing = true))

        spool.arrive(bytes.size.toLong(), SpoolOutcome.Complete)
        gif.offer(spool.view, current = true)
        assertTrue(checkNotNull(gif.timeline.value).moving)
    }

    @Test
    fun `a page that is not shown indexes only frame 1, publishes nothing before frame 1 has arrived, and is partial only while its file is downloading (ADR 0238)`() {
        val gif = spool.gif(MediaMotionStart.INSTANT)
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
        val gif = spool.gif(MediaMotionStart.INSTANT)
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
        val gif = spool.gif(MediaMotionStart.INSTANT)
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
        val gif = broken.gif(MediaMotionStart.INSTANT)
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
        val gif = spool.gif(MediaMotionStart.INSTANT)
        spool.arrive(endOfFrame(1))
        gif.offer(spool.view, current = true)
        assertFrame(gif, 0)
        spool.arrive(bytes.size.toLong(), SpoolOutcome.Complete)
        gif.offer(spool.view, current = true)

        spool.unreadable = true

        assertNull(gif.decodeFrame(played.lastIndex))
        assertTrue(gif.failure.value is IOException)
        assertArrayEquals(played[0].pixels, gif.decodeFrame(0))
        assertNull(gif.decodeFrame(1))
    }

    @Test
    fun `a download that fails after the trailer arrived is settled against the newest committed bytes, not the view the player last indexed (ADR 0238)`() {
        val failure = Result.failure<ReadyGif>(IOException("the bytes after the trailer failed"))
        val gif = spool.gif(MediaMotionStart.INSTANT)
        spool.arrive(endOfFrame(1))
        gif.offer(spool.view, current = true)
        assertEquals(false, gif.timeline.value?.complete)
        spool.arrive(bytes.size.toLong())

        gif.settleDownload(failure, spool.view, current = true, start = null)

        assertEquals(true, gif.timeline.value?.complete)
        val short = FakeSpool(bytes)
        val cut = short.gif(MediaMotionStart.INSTANT)
        short.arrive(endOfFrame(1))
        cut.offer(short.view, current = true)
        short.arrive(endOfFrame(2))
        assertTrue(runCatching { cut.settleDownload(failure, short.view, current = true, start = null) }.exceptionOrNull() is IOException)
    }

    @Test
    fun `a download result that arrives while the player still holds the previous transfer's view hands over to the live transfer instead of failing the old one (ADR 0238)`() {
        val failure = Result.failure<ReadyGif>(IOException("the bytes after the trailer failed"))
        val old = spool.gif(MediaMotionStart.INSTANT)
        spool.arrive(endOfFrame(1))
        old.offer(spool.view, current = true)
        spool.restart()
        spool.arrive(bytes.size.toLong())
        val live = spool.view.transferId
        assertTrue(live > old.transferId)
        val replacement = spool.gif(MediaMotionStart.INSTANT)

        val next = old.settleDownload(failure, spool.view, current = true, start = null)
        assertEquals(null, replacement.settleDownload(failure, spool.view, current = true, start = null))

        assertEquals(live, next)
        assertEquals(false, old.timeline.value?.complete)
        assertEquals(true, replacement.timeline.value?.complete)
    }

    @Test
    fun `a read failure of the previous transfer that arrives after the spool moved on hands over to the live transfer, and the same failure without a restart ends the load (ADR 0238)`() {
        val old = spool.gif(MediaMotionStart.INSTANT)
        spool.arrive(endOfFrame(1))
        old.offer(spool.view, current = true)
        spool.unreadable = true
        assertNull(old.decodeFrame(0))
        val failure = checkNotNull(old.failure.value)
        assertTrue(failure is IOException)
        assertTrue(runCatching { old.settleFailure(failure, spool.view) }.exceptionOrNull() === failure)

        spool.unreadable = false
        spool.restart()

        assertEquals(spool.view.transferId, old.settleFailure(failure, spool.view))
        assertTrue(spool.view.transferId > old.transferId)
    }

    private fun assertFrame(gif: StreamedViewerGif, frame: Int) {
        assertArrayEquals("frame $frame", played[frame].pixels, checkNotNull(gif.decodeFrame(frame)) { "frame $frame was not decoded" })
    }

    private fun endOfFrame(frame: Int, data: ByteArray = bytes): Long {
        val probe = FakeSpool(data)
        val gif = probe.gif(MediaMotionStart.INSTANT)
        var available = 0L
        while ((gif.timeline.value?.frames?.frameCount ?: 0) <= frame) {
            available += 1
            probe.arrive(available)
            gif.offer(probe.view, current = true)
        }
        return available
    }

    private companion object {
        const val STEADY_FRAMES = 12
        const val STEADY_DELAY_CS = 25
        const val UNKNOWN_BLOCK: Byte = 0x55
    }
}
