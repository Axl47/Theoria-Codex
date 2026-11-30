package com.theoriacodex.app.viewer

import com.theoriacodex.app.diagnostics.MediaMotionStart.ADAPTIVE_GATE
import com.theoriacodex.app.diagnostics.MediaMotionStart.INSTANT
import com.theoriacodex.app.diagnostics.debugDiagnosticsEnabled
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerGifMotionTest {
    @Test
    fun `instant motion starts as soon as frame 2 has arrived (ADR 0238)`() {
        assertFalse(gifMotionMayStart(INSTANT, progress(frames = 1, playMs = 100)))
        assertTrue(gifMotionMayStart(INSTANT, progress(frames = 2, playMs = 200)))
    }

    @Test
    fun `the adaptive gate holds frame 1 until a lead of 1,5 s and 15 percent of the bytes has arrived (ADR 0238)`() {
        assertFalse(gifMotionMayStart(ADAPTIVE_GATE, progress(frames = 2, playMs = 200)))
        assertFalse(gifMotionMayStart(ADAPTIVE_GATE, progress(frames = 20, playMs = 1_499, bytes = 50, total = 100)))
        assertFalse(gifMotionMayStart(ADAPTIVE_GATE, progress(frames = 20, playMs = 4_000, bytes = 14, total = 100)))
        assertTrue(gifMotionMayStart(ADAPTIVE_GATE, progress(frames = 20, playMs = GIF_MOTION_LEAD_MS, bytes = 15, total = 100)))
    }

    @Test
    fun `without a known length the adaptive gate needs only the 1,5 s lead (ADR 0238)`() {
        assertFalse(gifMotionMayStart(ADAPTIVE_GATE, progress(frames = 20, playMs = 1_499, bytes = 1, total = null, rate = 1e9)))
        assertTrue(gifMotionMayStart(ADAPTIVE_GATE, progress(frames = 20, playMs = 1_500, bytes = 1, total = null)))
    }

    @Test
    fun `the adaptive gate starts early when the download is on pace to finish before playback catches up (ADR 0238)`() {
        val early = progress(frames = GIF_MOTION_PACE_MIN_FRAMES, playMs = 400, bytes = 4_000_000, total = 50_000_000, rate = null)
        assertFalse(gifMotionMayStart(ADAPTIVE_GATE, early))
        val slow = progress(frames = GIF_MOTION_PACE_MIN_FRAMES, playMs = 400, bytes = 4_000_000, total = 50_000_000, rate = 9_000_000.0)
        assertFalse(gifMotionMayStart(ADAPTIVE_GATE, slow))
        val fast = progress(frames = GIF_MOTION_PACE_MIN_FRAMES, playMs = 400, bytes = 4_000_000, total = 50_000_000, rate = 10_000_000.0)
        assertTrue(gifMotionMayStart(ADAPTIVE_GATE, fast))
        val fewFrames = progress(frames = GIF_MOTION_PACE_MIN_FRAMES - 1, playMs = 400, bytes = 4_000_000, total = 50_000_000, rate = 1e12)
        assertFalse(gifMotionMayStart(ADAPTIVE_GATE, fewFrames))
    }

    @Test
    fun `every policy starts at the end of the file (ADR 0238)`() {
        listOf(ADAPTIVE_GATE, INSTANT).forEach { policy -> assertTrue(gifMotionMayStart(policy, progress(frames = 1, playMs = 100, complete = true))) }
    }

    @Test
    fun `the transfer rate is measured from the first observation after a half-second window, in virtual time (ADR 0238)`() {
        var now = 1_000L
        val rate = TransferRate { now }
        rate.observe(2_000L)
        now += GIF_MOTION_RATE_WINDOW_MS - 1
        rate.observe(5_000_000L)
        assertNull(rate.bytesPerSecond)
        now += 1
        rate.observe(2_002_000L)
        assertEquals(4_000_000.0, checkNotNull(rate.bytesPerSecond), 0.001)
    }

    @Test
    fun `a debug build plays the motion-start policy chosen in diagnostics (ADR 0103, 0238)`() {
        assertTrue(debugDiagnosticsEnabled)
        ViewerGifMotionStart.chooseForDebug(INSTANT)
        assertEquals(INSTANT, ViewerGifMotionStart.policy)
        ViewerGifMotionStart.chooseForDebug(ADAPTIVE_GATE)
        assertEquals(ADAPTIVE_GATE, ViewerGifMotionStart.policy)
    }

    private fun progress(frames: Int, playMs: Long, bytes: Long = 1, total: Long? = 100, rate: Double? = null, complete: Boolean = false) =
        GifMotionProgress(playMs, frames, bytes, total, rate, complete)
}
