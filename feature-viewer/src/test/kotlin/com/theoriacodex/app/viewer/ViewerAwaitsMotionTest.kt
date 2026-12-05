package com.theoriacodex.app.viewer

import com.theoriacodex.app.media.awaitsVideoStream
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerAwaitsMotionTest {
    @Test fun `an unresolved listing marked animated awaits motion even without a running time`() {
        val listing = testPost(source = SourceKey.RULE34VIDEO, full = null)
        assertTrue(listing.copy(preview = listing.preview.copy(isAnimated = true)).awaitsVideoStream)
    }

    @Test fun `an unresolved listing saved with only a running time awaits motion`() {
        assertTrue(testPost(source = SourceKey.IWARA, full = null, durationMs = 30_000L).awaitsVideoStream)
    }

    @Test fun `an unresolved gallery of stills does not`() {
        assertFalse(testPost(source = SourceKey.NHENTAI, full = null, mediaCount = 20).awaitsVideoStream)
    }
}
