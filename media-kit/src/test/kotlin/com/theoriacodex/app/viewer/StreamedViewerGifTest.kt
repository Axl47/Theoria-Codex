package com.theoriacodex.app.viewer

import com.theoriacodex.app.diagnostics.MediaMotionStart
import com.theoriacodex.app.media.gif.FrameOptions
import com.theoriacodex.app.media.gif.GifDecodeException
import com.theoriacodex.app.media.gif.GifLimits
import com.theoriacodex.app.media.gif.decodeAll
import com.theoriacodex.app.media.gif.randomGif
import com.theoriacodex.app.media.spool.SpoolOutcome
import com.theoriacodex.app.media.spool.SpoolView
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
    fun `a page that is not shown indexes only frame 1, and publishes it when it arrives after the header (ADR 0238)`() {
        val gif = spool.gif(MediaMotionStart.INSTANT)
        spool.arrive(endOfFrame(0) - 1)
        gif.offer(spool.view, current = false)
        assertEquals(0, checkNotNull(gif.timeline.value).frames.frameCount)

        spool.arrive(bytes.size.toLong(), SpoolOutcome.Complete)
        gif.offer(spool.view, current = false)
        val timeline = checkNotNull(gif.timeline.value)
        assertEquals(24, timeline.width)
        assertEquals(1, timeline.frames.frameCount)
        assertFalse(timeline.complete)
        assertEquals(timeline.frames.frameEndMs(0), timeline.playableUntilMs)
        assertFrame(gif, 0)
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

        assertEquals(GifDecodeException.Reason.CORRUPT, checkNotNull(gif.failure.value).reason)
        assertNull(gif.decodeFrame(0))
    }

    private fun assertFrame(gif: StreamedViewerGif, frame: Int) {
        assertArrayEquals("frame $frame", played[frame].pixels, checkNotNull(gif.decodeFrame(frame)) { "frame $frame was not decoded" })
    }

    private fun endOfFrame(frame: Int): Long {
        val probe = FakeSpool(bytes)
        val gif = probe.gif(MediaMotionStart.INSTANT)
        var available = 0L
        while ((gif.timeline.value?.frames?.frameCount ?: 0) <= frame) {
            available += 1
            probe.arrive(available)
            gif.offer(probe.view, current = true)
        }
        return available
    }

    private class FakeSpool(private val bytes: ByteArray) {
        var view = SpoolView(1L, 0L, bytes.size.toLong(), null)
            private set
        var now = 0L

        fun arrive(prefix: Long, outcome: SpoolOutcome? = null) {
            view = view.copy(contiguousPrefix = prefix, outcome = outcome)
        }

        fun restart() {
            view = SpoolView(view.transferId + 1, 0L, bytes.size.toLong(), null)
        }

        fun gif(policy: MediaMotionStart, limits: GifLimits = GifLimits()) =
            StreamedViewerGif(view.transferId, { view }, ::read, policy, { now }, limits)

        private fun read(at: SpoolView, position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
            check(at.transferId == view.transferId) { "Read from transfer ${at.transferId} after ${view.transferId}" }
            val count = minOf(length.toLong(), at.contiguousPrefix - position).toInt()
            if (count <= 0) return 0
            bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
            return count
        }
    }

    private companion object {
        const val UNKNOWN_BLOCK: Byte = 0x55
    }
}
