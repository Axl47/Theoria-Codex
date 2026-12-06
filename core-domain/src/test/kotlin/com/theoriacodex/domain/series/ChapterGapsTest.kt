package com.theoriacodex.domain.series

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import kotlin.random.Random
import org.junit.Test

class ChapterGapsTest {
    @Test
    fun `the whole numbers strictly between two chapters are missing (ADR 0254)`() {
        assertEquals(listOf(13..14), missingChapters(12f, 15f))
        assertEquals(emptyList<IntRange>(), missingChapters(12f, 12.5f))
        assertEquals(listOf(13..13), missingChapters(12.5f, 14f))
        assertEquals(listOf(13..14), missingChapters(12f, 14.5f))
        assertEquals(emptyList<IntRange>(), missingChapters(12f, 13f))
    }

    @Test
    fun `a missing number needs both chapters to be numbered and in order (ADR 0254)`() {
        assertEquals(emptyList<IntRange>(), missingChapters(null, 15f))
        assertEquals(emptyList<IntRange>(), missingChapters(12f, null))
        assertEquals(emptyList<IntRange>(), missingChapters(15f, 12f))
        assertEquals(emptyList<IntRange>(), missingChapters(12f, 12f))
        assertEquals(emptyList<IntRange>(), missingChapters(12f, Float.POSITIVE_INFINITY))
    }

    @Test
    fun `a number the series lists elsewhere is never reported missing, and holes split the range (ADR 0254)`() {
        assertEquals(listOf(14..14), missingChapters(12f, 15f, sortedSetOf(13)))
        assertEquals(listOf(13..13, 15..16), missingChapters(12f, 17f, sortedSetOf(14, 99)))
        assertEquals(emptyList<IntRange>(), missingChapters(12f, 15f, sortedSetOf(13, 14)))
    }

    @Test
    fun `numbering that is not a sequence names nothing and never allocates per number (ADR 0254)`() {
        assertEquals(emptyList<IntRange>(), missingChapters(1f, 20240101f))
        assertEquals(emptyList<IntRange>(), missingChapters(0f, 1e30f))
        assertEquals(emptyList<IntRange>(), missingChapters(-1e30f, 1e30f))
        assertEquals(emptyList<IntRange>(), missingChapters(-1f, 3f))
        assertEquals(emptyList<IntRange>(), missingChapters(2e9f, 3e9f))
        assertEquals(emptyList<IntRange>(), missingChapters(2.1e9f, 2.2e9f))
        assertEquals(listOf(1..50), missingChapters(0f, 51f))
        assertEquals(emptyList<IntRange>(), missingChapters(0f, 52f))
        assertEquals(listOf(1..30, 32..51), missingChapters(0f, 52f, sortedSetOf(31)))
    }

    @Test
    fun `arbitrary numbering never throws and only names listed-free numbers between the chapters (ADR 0254)`() {
        val random = Random(254)
        val floats = listOf(
            -1e12f, -1f, -0.5f, 0f, 0.5f, 1f, 12f, 12.5f, 13f, 14f, 15.5f, 40f, 51f, 52f, 100f, 1e9f, 2.1e9f, 1e12f,
            Float.MAX_VALUE, -Float.MAX_VALUE, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
        )
        val ints = listOf(Int.MIN_VALUE, -1, 0, 1, 12, 13, 14, 15, 16, 30, 31, 40, 50, 51, 52, Int.MAX_VALUE - 1, Int.MAX_VALUE)
        repeat(500) {
            val previous = if (random.nextInt(10) == 0) null else floats.random(random)
            val next = if (random.nextInt(10) == 0) null else floats.random(random)
            val listed = sortedSetOf<Int>().apply {
                repeat(random.nextInt(8)) { add(if (random.nextBoolean()) ints.random(random) else random.nextInt(-5, 60)) }
            }
            val missing = missingChapters(previous, next, listed).flatMap { it.toList() }
            assertTrue("$previous..$next has ${missing.size}", missing.size <= MAX_MISSING_CHAPTERS)
            missing.forEach { number ->
                assertFalse("$number is listed in $listed", number in listed)
                assertTrue("$number outside $previous..$next", previous != null && next != null && number > previous && number < next)
            }
        }
    }
}
