package com.theoriacodex.app.vision

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class FrameMixMathTest {
    @Test
    fun `a single picture keeps its own scores (ADR 0092)`() {
        val scores = floatArrayOf(0.9f, 0.4f, 0.1f)

        assertArrayEquals(scores, combineScores(listOf(scores), listOf(1)), 1e-6f)
    }

    @Test
    fun `each score is the mean of its top third of weighted pictures (ADR 0092)`() {
        val combined = combineScores(
            listOf(floatArrayOf(0.9f, 0.0f), floatArrayOf(0.1f, 0.8f), floatArrayOf(0.2f, 0.3f)),
            listOf(1, 2, 1),
        )

        assertArrayEquals(floatArrayOf(0.55f, 0.8f), combined, 1e-6f)
    }

    @Test
    fun `the embedding is the weighted mean direction at unit length (ADR 0092)`() {
        val combined = combineEmbeddings(listOf(floatArrayOf(2f, 0f), floatArrayOf(0f, 1f)), listOf(1, 1))

        assertArrayEquals(floatArrayOf(0.70710677f, 0.70710677f), combined, 1e-6f)
    }

    @Test
    fun `a heavier picture pulls the embedding toward its direction (ADR 0092)`() {
        val combined = combineEmbeddings(listOf(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f)), listOf(3, 1))

        assertArrayEquals(floatArrayOf(0.94868326f, 0.31622776f), combined, 1e-6f)
    }
}
