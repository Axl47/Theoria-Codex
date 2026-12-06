package com.theoriacodex.domain.series

import org.junit.Assert.assertEquals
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
        assertEquals(listOf(14..14), missingChapters(12f, 15f, setOf(13f)))
        assertEquals(listOf(13..13, 15..16), missingChapters(12f, 17f, listOf(14f, 14f, 13.5f, 99f)))
        assertEquals(emptyList<IntRange>(), missingChapters(12f, 15f, setOf(13f, 14f)))
    }

    @Test
    fun `numbering that is not a sequence names nothing and never allocates per number (ADR 0254)`() {
        assertEquals(emptyList<IntRange>(), missingChapters(1f, 20240101f))
        assertEquals(emptyList<IntRange>(), missingChapters(0f, 1e30f))
        assertEquals(emptyList<IntRange>(), missingChapters(-1e30f, 1e30f))
        assertEquals(listOf(1..50), missingChapters(0f, 51f))
        assertEquals(emptyList<IntRange>(), missingChapters(0f, 52f))
        assertEquals(listOf(1..30, 32..51), missingChapters(0f, 52f, setOf(31f)))
    }
}
