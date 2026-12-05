package com.theoriacodex.app.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MediaTimelineBarMathTest {
    @Test fun `buffered track draws only past the playhead, clamps to track width, and skips unknown values`() {
        assertNull(viewerBufferedTrackEnd(null, trailingStart = 50f, width = 200f))
        assertNull(viewerBufferedTrackEnd(Float.NaN, trailingStart = 50f, width = 200f))
        assertNull(viewerBufferedTrackEnd(0.25f, trailingStart = 50f, width = 200f))
        assertNull(viewerBufferedTrackEnd(0.10f, trailingStart = 50f, width = 200f))
        assertEquals(150f, viewerBufferedTrackEnd(0.75f, trailingStart = 50f, width = 200f))
        assertEquals(200f, viewerBufferedTrackEnd(1.50f, trailingStart = 50f, width = 200f))
    }
}
