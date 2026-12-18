package com.theoriacodex.app.search

import android.view.MotionEvent
import com.theoriacodex.app.search.StandingFrameRate.Companion.STANDING_FEED_FRAME_RATE
import com.theoriacodex.app.search.StandingFrameRate.Companion.TOUCH_QUIET_MS
import com.theoriacodex.app.search.StandingFrameRate.Companion.UNCAPPED
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class StandingFrameRateTest {
    private class Harness {
        var now = 0L
        val applied = mutableListOf<Float>()
        private val tasks = mutableListOf<Pair<Long, () -> Unit>>()
        val frameRate = StandingFrameRate(
            apply = { applied += it },
            clock = { now },
            schedule = { delayMs, block -> tasks += (now + delayMs) to block },
        )

        val rate: Float
            get() = applied.lastOrNull() ?: UNCAPPED

        fun advance(ms: Long) {
            val until = now + ms
            while (true) {
                val next = tasks.filter { it.first <= until }.minByOrNull { it.first } ?: break
                tasks.remove(next)
                now = maxOf(now, next.first)
                next.second()
            }
            now = until
        }
    }

    @Test
    fun `the window asks for 60 Hz while any card holds and lets go when the last one ends (ADR 0317)`() {
        val harness = Harness()
        harness.frameRate.hold()
        harness.frameRate.hold()
        assertEquals(STANDING_FEED_FRAME_RATE, harness.rate)
        harness.frameRate.release()
        assertEquals(STANDING_FEED_FRAME_RATE, harness.rate)
        harness.frameRate.release()
        assertEquals(UNCAPPED, harness.rate)
    }

    @Test
    fun `a touch lifts the request at once and it returns after a quiet second (ADR 0317)`() {
        val harness = Harness()
        harness.frameRate.hold()
        harness.frameRate.onTouch(MotionEvent.ACTION_DOWN)
        assertEquals(UNCAPPED, harness.rate)
        harness.advance(5_000)
        harness.frameRate.onTouch(MotionEvent.ACTION_UP)
        harness.advance(TOUCH_QUIET_MS - 1)
        assertEquals(UNCAPPED, harness.rate)
        harness.advance(1)
        assertEquals(STANDING_FEED_FRAME_RATE, harness.rate)
    }

    @Test
    fun `another window taking focus lifts the request until a quiet second after it returns (ADR 0317)`() {
        val harness = Harness()
        harness.frameRate.hold()
        harness.frameRate.onFocus(false)
        assertEquals(UNCAPPED, harness.rate)
        harness.advance(5_000)
        assertEquals(UNCAPPED, harness.rate)
        harness.frameRate.onFocus(true)
        harness.advance(TOUCH_QUIET_MS - 1)
        assertEquals(UNCAPPED, harness.rate)
        harness.advance(1)
        assertEquals(STANDING_FEED_FRAME_RATE, harness.rate)
    }

    @Test
    fun `holds, input, focus and time in any order leave the request matching them (ADR 0317)`() {
        repeat(300) { seed ->
            val random = Random(seed)
            val harness = Harness()
            var holds = 0
            var touching = false
            var focused = true
            var lastInput: Long? = null
            repeat(80) {
                when (random.nextInt(7)) {
                    0 -> harness.frameRate.hold().also { holds++ }
                    1 -> if (holds > 0) harness.frameRate.release().also { holds-- }
                    2 -> harness.frameRate.onTouch(MotionEvent.ACTION_DOWN).also { touching = true }
                    3 -> harness.frameRate.onTouch(if (random.nextBoolean()) MotionEvent.ACTION_UP else MotionEvent.ACTION_CANCEL)
                        .also {
                            touching = false
                            lastInput = harness.now
                        }
                    4 -> harness.frameRate.onInput().also { lastInput = harness.now }
                    5 -> random.nextBoolean().let { hasFocus ->
                        harness.frameRate.onFocus(hasFocus)
                        if (hasFocus != focused) lastInput = harness.now
                        focused = hasFocus
                    }
                    else -> harness.advance(random.nextLong(1, 2 * TOUCH_QUIET_MS))
                }
                val quiet = lastInput?.let { harness.now - it >= TOUCH_QUIET_MS } ?: true
                val expected = if (holds > 0 && !touching && focused && quiet) STANDING_FEED_FRAME_RATE else UNCAPPED
                assertEquals("seed $seed at ${harness.now} ms", expected, harness.rate)
            }
        }
    }
}
