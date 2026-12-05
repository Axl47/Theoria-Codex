package com.theoriacodex.app.viewer

import com.theoriacodex.app.media.awaitsVideoStream
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerAwaitsMotionTest {
    @Test fun `an unresolved video listing awaits motion even without a running time`() {
        assertTrue(testPost(source = SourceKey.RULE34VIDEO, full = null, isVideo = true).awaitsVideoStream)
    }

    @Test fun `an unresolved gallery of stills does not`() {
        assertFalse(testPost(source = SourceKey.NHENTAI, full = null, mediaCount = 20).awaitsVideoStream)
    }
}
