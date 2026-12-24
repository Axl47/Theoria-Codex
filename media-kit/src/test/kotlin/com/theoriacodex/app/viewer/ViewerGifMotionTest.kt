package com.theoriacodex.app.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ViewerGifMotionTest {
    @Test
    fun `motion starts on a lead of 1,5 s and 15 percent of the bytes (ADR 0238)`() {
        assertNull(gifMotionRule(progress(frames = 2, playMs = 200)))
        assertNull(gifMotionRule(progress(frames = 20, playMs = 1_499, bytes = 50, total = 100)))
        assertNull(gifMotionRule(progress(frames = 20, playMs = 4_000, bytes = 14, total = 100)))
        assertEquals(GifMotionRule.LEAD, gifMotionRule(progress(frames = 20, playMs = GIF_MOTION_LEAD_MS, bytes = 15, total = 100)))
    }

    @Test
    fun `without a known length motion needs only the 1,5 s lead (ADR 0238)`() {
        assertNull(gifMotionRule(progress(frames = 20, playMs = 1_499, bytes = 1, total = null, rate = 1e9)))
        assertEquals(GifMotionRule.LEAD, gifMotionRule(progress(frames = 20, playMs = GIF_MOTION_LEAD_MS, bytes = 1, total = null)))
    }

    @Test
    fun `motion starts once the download is on pace to finish before playback catches up (ADR 0238)`() {
        fun early(rate: Double?, frames: Int = GIF_MOTION_PACE_MIN_FRAMES) =
            gifMotionRule(progress(frames = frames, playMs = 400, bytes = 4_000_000, total = 50_000_000, rate = rate))
        assertNull(early(rate = null))
        assertNull(early(rate = 9_000_000.0))
        assertEquals(GifMotionRule.PACE, early(rate = 10_000_000.0))
        assertNull(early(rate = 1e12, frames = GIF_MOTION_PACE_MIN_FRAMES - 1))
    }

    @Test
    fun `while playback is short of the frontier, pace or a fresh 1,5 s moves it on, and once playback is held there only the 1,5 s does (ADR 0238)`() {
        val released = 1_500L
        val onPace = progress(frames = 20, playMs = 1_600, bytes = 25_000_000, total = 50_000_000, rate = 1e12)
        assertEquals(GifMotionRule.PACE, gifMotionRule(onPace, released, held = false))
        val nearlyThere = progress(frames = 20, playMs = 2_000, bytes = 46_000_000, total = 50_000_000, rate = 4_000_000.0)
        assertEquals(GifMotionRule.PACE, gifMotionRule(nearlyThere, 600L))
        assertNull(gifMotionRule(nearlyThere, 2_000L))
        assertNull(gifMotionRule(onPace, released, held = true))
        assertNull(gifMotionRule(progress(frames = 29, playMs = 2_999, bytes = 30, rate = 1e12), released, held = true))
        listOf(true, false).forEach { held ->
            assertEquals(GifMotionRule.LEAD, gifMotionRule(progress(frames = 30, playMs = 3_000, bytes = 30, rate = 1.0), released, held))
        }
    }

    @Test
    fun `the end of the file always releases motion, also a remainder shorter than the lead (ADR 0238)`() {
        assertEquals(GifMotionRule.COMPLETE, gifMotionRule(progress(frames = 1, playMs = 100, complete = true)))
        assertEquals(GifMotionRule.COMPLETE, gifMotionRule(progress(frames = 23, playMs = 2_300, bytes = 100, complete = true), 1_500L, held = true))
    }

    @Test
    fun `the transfer rate is measured from the first committed bytes after a half-second window, in virtual time, so connection set-up and admission waits do not count (ADR 0238)`() {
        var now = 1_000L
        val rate = TransferRate { now }
        rate.observe(0L)
        now += GIF_MOTION_RATE_WINDOW_MS * 4
        rate.observe(0L)
        rate.observe(2_000L)
        now += GIF_MOTION_RATE_WINDOW_MS - 1
        rate.observe(5_000_000L)
        assertNull(rate.bytesPerSecond)
        now += 1
        rate.observe(2_002_000L)
        assertEquals(4_000_000.0, checkNotNull(rate.bytesPerSecond), 0.001)
    }

    private fun progress(frames: Int, playMs: Long, bytes: Long = 1, total: Long? = 100, rate: Double? = null, complete: Boolean = false) =
        GifMotionProgress(playMs, frames, bytes, total, rate, complete)
}
