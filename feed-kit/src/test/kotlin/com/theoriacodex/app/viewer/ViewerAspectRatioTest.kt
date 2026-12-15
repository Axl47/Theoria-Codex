package com.theoriacodex.app.viewer

import com.theoriacodex.app.testing.testPost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ViewerAspectRatioTest {
    @Test
    fun `known dimensions give width over height`() {
        assertEquals(16f / 9f, viewerAspectRatio(testPost(width = 1920, height = 1080)))
        assertEquals(0.5f, viewerAspectRatio(testPost(width = 500, height = 1000)))
    }

    @Test
    fun `a missing dimension gives no ratio`() {
        assertNull(viewerAspectRatio(testPost(width = null, height = 1080)))
        assertNull(viewerAspectRatio(testPost(width = 1920, height = null)))
    }

    @Test
    fun `a zero or negative dimension gives no ratio`() {
        listOf(0, -1).forEach { invalid ->
            assertNull(viewerAspectRatio(testPost(width = invalid, height = 1080)))
            assertNull(viewerAspectRatio(testPost(width = 1920, height = invalid)))
        }
    }
}
