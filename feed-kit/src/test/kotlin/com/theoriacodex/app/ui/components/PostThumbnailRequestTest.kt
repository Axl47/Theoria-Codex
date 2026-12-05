package com.theoriacodex.app.ui.components

import android.app.Application
import coil.request.CachePolicy
import com.theoriacodex.app.testing.testPost
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PostThumbnailRequestTest {
    @Test
    fun `a cached-only thumbnail never asks the network for its preview (ADR 0246)`() {
        val context = RuntimeEnvironment.getApplication()

        assertEquals(CachePolicy.DISABLED, postThumbnailRequest(context, testPost(), cachedOnly = true)?.networkCachePolicy)
        assertEquals(CachePolicy.ENABLED, postThumbnailRequest(context, testPost(), cachedOnly = false)?.networkCachePolicy)
    }
}
