package com.theoriacodex.app.viewer

import androidx.compose.runtime.snapshots.Snapshot
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class VerticalPageShapesTest {
    @Test fun `a painted shape always wins, a file's size counts only before it, and unknown pages borrow the latest painted one (ADR 0345)`() {
        val random = Random(1129)
        repeat(200) {
            val shapes = VerticalPageShapes(fallback = 0.7f)
            val painted = HashMap<Int, Float>()
            val measured = HashMap<Int, Float>()
            var latest = 0.7f
            repeat(60) {
                val index = random.nextInt(5)
                val width = random.nextInt(-1, 20) * 100
                val height = random.nextInt(-1, 40) * 100
                val valid = width > 0 && height > 0
                if (random.nextBoolean()) {
                    shapes.painted(index, width.toFloat(), height.toFloat())
                    if (valid) painted[index] = width.toFloat() / height
                    if (valid) latest = width.toFloat() / height
                } else {
                    shapes.measured(index, width, height)
                    if (valid && index !in painted && index !in measured) measured[index] = width.toFloat() / height
                }
                for (page in 0 until 5) {
                    assertEquals(painted[page] ?: measured[page], shapes.shape(page))
                    assertEquals(shapes.shape(page) != null, shapes.known(page))
                }
                assertEquals(latest, shapes.latest)
            }
        }
    }

    @Test fun `a painted picture whose shape is its file's but for rounding leaves the file's shape alone (ADR 0345)`() {
        val shapes = VerticalPageShapes(fallback = 0.7f)
        shapes.measured(0, 720, 40_000)
        shapes.painted(0, 280f, 15_534f)
        assertEquals(720f / 40_000f, shapes.shape(0))
        assertEquals(720f / 40_000f, shapes.latest)
        shapes.painted(0, 300f, 15_534f)
        assertEquals(300f / 15_534f, shapes.shape(0))
    }

    @Test fun `a page first asked about while a composition is under way can be read inside it (ADR 0345)`() {
        val shapes = VerticalPageShapes(fallback = 0.7f)
        val composition = Snapshot.takeSnapshot()
        try {
            shapes.known(0)
            assertEquals(null, composition.enter { shapes.shape(0) })
        } finally {
            composition.dispose()
        }
    }
}
