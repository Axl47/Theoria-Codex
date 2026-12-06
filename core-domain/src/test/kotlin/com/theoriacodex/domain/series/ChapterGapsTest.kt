package com.theoriacodex.domain.series

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChapterGapsTest {
    @Test
    fun `the whole numbers strictly between two chapters are missing (ADR 0254)`() {
        assertEquals(13..14, missingChapters(12f, 15f))
        assertNull(missingChapters(12f, 12.5f))
        assertEquals(13..13, missingChapters(12.5f, 14f))
        assertEquals(13..14, missingChapters(12f, 14.5f))
        assertNull(missingChapters(12f, 13f))
    }

    @Test
    fun `a missing number needs both chapters to be numbered and in order (ADR 0254)`() {
        assertNull(missingChapters(null, 15f))
        assertNull(missingChapters(12f, null))
        assertNull(missingChapters(15f, 12f))
        assertNull(missingChapters(12f, 12f))
        assertNull(missingChapters(12f, Float.POSITIVE_INFINITY))
    }

    @Test
    fun `a number the series lists elsewhere is never reported missing (ADR 0254)`() {
        assertEquals(14..14, missingChapters(12f, 15f, setOf(13f)))
        assertEquals(13..13, missingChapters(12f, 15f, setOf(14f)))
        assertNull(missingChapters(12f, 15f, setOf(13f, 14f)))
        assertNull(missingChapters(12f, 16f, setOf(14f)))
    }
}
