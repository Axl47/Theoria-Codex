package com.theoriacodex.app.viewer

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class VerticalPageShapesTest {
    @Test fun `a painted shape always wins, a file's size counts only before it, and unknown pages borrow the latest (ADR 0345)`() {
        val random = Random(1129)
        repeat(200) {
            val shapes = VerticalPageShapes(fallback = 0.7f)
            val painted = HashMap<Int, Float>()
            val measured = HashMap<Int, Float>()
            var latest = 0.7f
            repeat(60) {
                val index = random.nextInt(5)
                val width = random.nextInt(-1, 2000)
                val height = random.nextInt(-1, 4000)
                val valid = width > 0 && height > 0
                if (random.nextBoolean()) {
                    shapes.painted(index, width.toFloat(), height.toFloat())
                    if (valid) painted[index] = width.toFloat() / height
                    if (valid) latest = width.toFloat() / height
                } else {
                    shapes.measured(index, width, height)
                    if (valid && index !in painted && index !in measured) {
                        measured[index] = width.toFloat() / height
                        latest = width.toFloat() / height
                    }
                }
                for (page in 0 until 5) {
                    assertEquals(painted[page] ?: measured[page], shapes.shape(page))
                    assertEquals(shapes.shape(page) != null, shapes.known(page))
                }
                assertEquals(latest, shapes.latest)
            }
        }
    }
}
