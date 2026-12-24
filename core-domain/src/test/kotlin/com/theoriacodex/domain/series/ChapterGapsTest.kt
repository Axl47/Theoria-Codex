package com.theoriacodex.domain.series

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class ChapterGapsTest {
    @Test fun `a gap names the whole chapters between two numbers that the series does not list`() {
        assertEquals(listOf(13..14), missingChapters(12f, 15f))
        assertEquals(emptyList<IntRange>(), missingChapters(12f, 12.5f))
        assertEquals(listOf(13..13), missingChapters(12.5f, 14f))
        assertEquals(listOf(13..13, 15..15), missingChapters(12f, 16f, listOf(16f, 14f, 3f, 14f)))
        assertEquals(emptyList<IntRange>(), missingChapters(-1f, 4f))
        assertEquals(emptyList<IntRange>(), missingChapters(null, 4f))
        assertEquals(emptyList<IntRange>(), missingChapters(9f, 4f))
        assertEquals(emptyList<IntRange>(), missingChapters(1f, 20_240_101f))
    }

    @Test fun `full-width digits number a volume or a chapter like plain ones (ADR 0312)`() {
        fun numberedByVolume(name: String) = SeriesEntry("/3", name, 3f).numberedByVolume
        assertTrue(numberedByVolume("Vol.３"))
        assertTrue(numberedByVolume("Ｖｏｌ．３　第１２話"))
        assertFalse(numberedByVolume("Vol.３ 第3話"))
        assertFalse(numberedByVolume("Vol.3 第３話"))
    }

    @Test fun `every named chapter lies inside the gap, is unlisted, and none is left out`() {
        val random = Random(296)
        repeat(2_000) {
            val previous = random.nextInt(0, 60) + random.nextInt(2) / 2f
            val next = previous + random.nextInt(0, 30) + random.nextInt(2) / 2f
            val listed = List(random.nextInt(0, 20)) { random.nextInt(-5, 100).toFloat() }
            val expected = (0..120).filter { it > previous && it < next && it.toFloat() !in listed }
            val named = missingChapters(previous, next, listed).flatMap { range -> range.toList() }
            assertEquals("$previous..$next listing $listed", expected.takeIf { it.size <= MAX_MISSING_CHAPTERS }.orEmpty(), named)
        }
    }
}
