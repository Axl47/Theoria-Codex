package com.theoriacodex.app.viewer

import com.theoriacodex.app.diagnostics.MediaMotionStart.ADAPTIVE_GATE
import com.theoriacodex.app.diagnostics.MediaMotionStart
import com.theoriacodex.app.diagnostics.MediaMotionStart.INSTANT
import com.theoriacodex.app.diagnostics.MediaMotionStart.PACE_ONLY
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ViewerGifMotionTest {
    @Test
    fun `instant motion starts as soon as frame 2 has arrived and resumes at once after a hold (ADR 0238)`() {
        assertNull(gifMotionRule(INSTANT, progress(frames = 1, playMs = 100)))
        assertEquals(GifMotionRule.INSTANT, gifMotionRule(INSTANT, progress(frames = 2, playMs = 200)))
        assertEquals(GifMotionRule.INSTANT, gifMotionRule(INSTANT, progress(frames = 3, playMs = 300), heldAtMs = 200))
    }

    @Test
    fun `the adaptive gate opens on a lead of 1,5 s and 15 percent of the bytes (ADR 0238)`() {
        assertNull(gifMotionRule(ADAPTIVE_GATE, progress(frames = 2, playMs = 200)))
        assertNull(gifMotionRule(ADAPTIVE_GATE, progress(frames = 20, playMs = 1_499, bytes = 50, total = 100)))
        assertNull(gifMotionRule(ADAPTIVE_GATE, progress(frames = 20, playMs = 4_000, bytes = 14, total = 100)))
        assertEquals(GifMotionRule.LEAD, gifMotionRule(ADAPTIVE_GATE, progress(frames = 20, playMs = GIF_MOTION_LEAD_MS, bytes = 15, total = 100)))
    }

    @Test
    fun `without a known length the adaptive and pace gates need only the 1,5 s lead (ADR 0238)`() {
        listOf(ADAPTIVE_GATE, PACE_ONLY).forEach { policy ->
            assertNull(gifMotionRule(policy, progress(frames = 20, playMs = 1_499, bytes = 1, total = null, rate = 1e9)))
            assertEquals(GifMotionRule.LEAD, gifMotionRule(policy, progress(frames = 20, playMs = GIF_MOTION_LEAD_MS, bytes = 1, total = null)))
        }
    }

    @Test
    fun `the adaptive and pace gates open once the download is on pace to finish before playback catches up (ADR 0238)`() {
        listOf(ADAPTIVE_GATE, PACE_ONLY).forEach { policy ->
            assertNull(gifMotionRule(policy, progress(frames = GIF_MOTION_PACE_MIN_FRAMES, playMs = 400, bytes = 4_000_000, total = 50_000_000, rate = null)))
            assertNull(gifMotionRule(policy, progress(frames = GIF_MOTION_PACE_MIN_FRAMES, playMs = 400, bytes = 4_000_000, total = 50_000_000, rate = 9_000_000.0)))
            assertEquals(
                GifMotionRule.PACE,
                gifMotionRule(policy, progress(frames = GIF_MOTION_PACE_MIN_FRAMES, playMs = 400, bytes = 4_000_000, total = 50_000_000, rate = 10_000_000.0)),
            )
            assertNull(gifMotionRule(policy, progress(frames = GIF_MOTION_PACE_MIN_FRAMES - 1, playMs = 400, bytes = 4_000_000, total = 50_000_000, rate = 1e12)))
        }
    }

    @Test
    fun `with a known length the pace gate ignores the lead (ADR 0238)`() {
        val leadOnly = progress(frames = 15, playMs = 1_500, bytes = 35_000_000, total = 50_000_000, rate = 2_000_000.0)
        assertEquals(GifMotionRule.LEAD, gifMotionRule(ADAPTIVE_GATE, leadOnly))
        assertNull(gifMotionRule(PACE_ONLY, leadOnly))
        assertEquals(GifMotionRule.PACE, gifMotionRule(PACE_ONLY, progress(frames = 21, playMs = 2_100, bytes = 46_000_000, total = 50_000_000, rate = 2_000_000.0)))
    }

    @Test
    fun `after a hold at the frontier the adaptive gate resumes only on a fresh 1,5 s lead or pace from the hold (ADR 0238)`() {
        val held = 1_500L
        assertNull(gifMotionRule(ADAPTIVE_GATE, progress(frames = 20, playMs = 2_999, bytes = 30, total = 100, rate = 1.0), heldAtMs = held))
        assertEquals(GifMotionRule.LEAD, gifMotionRule(ADAPTIVE_GATE, progress(frames = 30, playMs = 3_000, bytes = 30, total = 100, rate = 1.0), heldAtMs = held))
        val nearlyThere = progress(frames = 20, playMs = 2_000, bytes = 46_000_000, total = 50_000_000, rate = 4_000_000.0)
        assertNull(gifMotionRule(ADAPTIVE_GATE, nearlyThere, heldAtMs = 2_000L))
        assertEquals(GifMotionRule.PACE, gifMotionRule(ADAPTIVE_GATE, nearlyThere, heldAtMs = 600L))
    }

    @Test
    fun `when less animation remains than the lead, a held gate resumes at the end of the file and never stays shut (ADR 0238)`() {
        val held = 1_500L
        listOf(ADAPTIVE_GATE, PACE_ONLY).forEach { policy ->
            assertNull(gifMotionRule(policy, progress(frames = 22, playMs = 2_200, bytes = 47_000_000, total = 50_000_000, rate = 2_000_000.0), heldAtMs = held))
            assertEquals(
                GifMotionRule.COMPLETE,
                gifMotionRule(policy, progress(frames = 23, playMs = 2_300, bytes = 50_000_000, total = 50_000_000, rate = 2_000_000.0, complete = true), heldAtMs = held),
            )
        }
    }

    @Test
    fun `every policy starts at the end of the file (ADR 0238)`() {
        MediaMotionStart.entries.forEach { policy ->
            assertEquals(GifMotionRule.COMPLETE, gifMotionRule(policy, progress(frames = 1, playMs = 100, complete = true)))
        }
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

    @Test
    fun `the transfer rate keeps the largest jump of the contiguous prefix, when a parallel range joins it (ADR 0238)`() {
        val rate = TransferRate { 0L }
        listOf(100_000L, 150_000L, 900_000L, 950_000L, 400_000L, 500_000L).forEach(rate::observe)
        assertEquals(750_000L, rate.stepBytes)
    }

    @Test
    fun `the pace gate opens only once the arrived play outlasts the prefix's largest step and the download stays on pace with that step still to come (ADR 0238)`() {
        listOf(ADAPTIVE_GATE, PACE_ONLY).forEach { policy ->
            val early = progress(frames = GIF_MOTION_PACE_MIN_FRAMES, playMs = 147, bytes = 200_000, total = 4_900_000, rate = 2_000_000.0)
            assertEquals(GifMotionRule.PACE, gifMotionRule(policy, early))
            assertNull(gifMotionRule(policy, early.withStep(400_000)))
            val later = progress(frames = 8, playMs = 735, bytes = 1_000_000, total = 4_900_000, rate = 1_200_000.0)
            assertEquals(GifMotionRule.PACE, gifMotionRule(policy, later.withStep(300_000)))
            assertNull(gifMotionRule(policy, later.withStep(500_000)))
            val last = progress(frames = 35, playMs = 3_527, bytes = 4_800_000, total = 4_900_000, rate = 1_200_000.0)
            assertEquals(GifMotionRule.PACE, gifMotionRule(policy, last.withStep(2_000_000)))
        }
    }

    private fun GifMotionProgress.withStep(bytes: Long) =
        GifMotionProgress(arrivedPlayMs, arrivedFrames, arrivedBytes, totalBytes, bytesPerSecond, complete, stepBytes = bytes)


    private fun progress(frames: Int, playMs: Long, bytes: Long = 1, total: Long? = 100, rate: Double? = null, complete: Boolean = false) =
        GifMotionProgress(playMs, frames, bytes, total, rate, complete)
}
