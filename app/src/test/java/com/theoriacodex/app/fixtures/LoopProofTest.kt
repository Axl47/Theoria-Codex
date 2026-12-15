package com.theoriacodex.app.fixtures

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoopProofTest {
    private val proof = LoopProof(fileSeconds = 12)

    @Test
    fun `the readings from Main run 47712085263 prove a twelve second loop`() {
        val readings = listOf(
            PlayheadReading(7, 89_231), PlayheadReading(9, 90_926), PlayheadReading(0, 93_970), PlayheadReading(2, 95_395),
        )

        val loops = readings.zipWithNext(proof::loopLengthSeconds)

        assertFalse("a reading fell in the last two seconds", readings.any { it.positionSeconds >= 10 })
        assertNull(loops.first())
        assertEquals(12.04, checkNotNull(loops[1]), 0.01)
        assertTrue(proof.coversTheFile(checkNotNull(loops[1])))
        assertNull(loops.last())
    }

    @Test
    fun `a loop that wraps three seconds early is not the complete file`() {
        val loopSeconds = checkNotNull(proof.loopLengthSeconds(PlayheadReading(7, 0), PlayheadReading(1, 3_000)))

        assertEquals(9.0, loopSeconds, 0.0)
        assertFalse(proof.coversTheFile(loopSeconds))
    }

    @Test
    fun `readings far enough apart for two wraps prove nothing`() {
        assertNull(proof.loopLengthSeconds(PlayheadReading(9, 0), PlayheadReading(8, 12_000)))
    }

    @Test
    fun `a shortened loop that wraps twice between slow polls proves nothing`() {
        assertNull(proof.loopLengthSeconds(PlayheadReading(5, 0), PlayheadReading(0, 7_000)))
        assertNull(proof.loopLengthSeconds(PlayheadReading(6, 0), PlayheadReading(0, 6_000)))
    }

    @Test
    fun `frame clock stamps stay accurate when one tree walk takes a second and a half longer`() {
        val beforeFrame = 100_000L
        val afterFrame = beforeFrame + 3_900
        val shortWalk = 1_500L
        val longWalk = shortWalk + 1_500

        fun loopStampedAt(before: Long, after: Long) =
            checkNotNull(proof.loopLengthSeconds(PlayheadReading(9, before), PlayheadReading(0, after)))

        assertTrue(proof.coversTheFile(loopStampedAt(beforeFrame, afterFrame)))
        assertFalse(proof.coversTheFile(loopStampedAt(beforeFrame + shortWalk, afterFrame + longWalk)))
    }
}
