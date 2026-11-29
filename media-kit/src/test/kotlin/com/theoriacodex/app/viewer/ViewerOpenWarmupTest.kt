package com.theoriacodex.app.viewer

import com.theoriacodex.app.source.PostResolutionFlights
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.VideoQuality
import com.theoriacodex.domain.model.VideoVariant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewerOpenWarmupTest {
    private val clip = ImageRef("https://cdn.test/preview.mp4", null, "video/mp4")
    private val full = ImageRef(
        "https://cdn.test/full.mp4", null, "video/mp4",
        videoVariants = listOf(
            VideoVariant("https://cdn.test/full-1080.mp4", height = 1_080, original = true),
            VideoVariant("https://cdn.test/full-480.mp4", height = 480),
        ),
    )
    private val image = ImageRef("https://cdn.test/page.jpg", null, "image/jpeg")

    @Test fun `a press warms the resolved video at the user's quality and never a stand-in clip (ADR 0229)`() = runTest {
        val listing = post(SourceKey.RULE34VIDEO, media = listOf(clip))
        val warmed = mutableListOf<String>()
        var requests = 0

        warmup(warmed) { requests++; listing.copy(media = listOf(full)) }.onPress(listing)
        advanceUntilIdle()

        assertEquals(1, requests)
        assertEquals(listOf("https://cdn.test/full-480.mp4"), warmed)
    }

    @Test fun `a press warms only a video the Viewer opens on, never one later in a gallery (ADR 0229)`() = runTest {
        val warmed = mutableListOf<String>()
        val warmup = warmup(warmed) { null }

        warmup.onPress(post(SourceKey.PIXIV, media = listOf(image, full)))
        warmup.onPress(post(SourceKey.DANBOORU, media = emptyList()).copy(full = full))
        advanceUntilIdle()

        assertEquals(listOf("https://cdn.test/full-480.mp4"), warmed)
    }

    private fun TestScope.warmup(warmed: MutableList<String>, resolve: suspend (PostId) -> Post?) = ViewerOpenWarmup(
        resolutions = PostResolutionFlights(),
        resolve = resolve,
        quality = { VideoQuality.DATA_SAVER },
        warm = { request -> warmed += request.location },
        scope = this,
        dispatcher = StandardTestDispatcher(testScheduler),
    )

    private fun post(source: SourceKey, media: List<ImageRef>) = Post(
        id = PostId(source, "1"),
        preview = ImageRef("https://cdn.test/preview.jpg", null, "image/jpeg"),
        full = null,
        media = media,
        pageUrl = "https://cdn.test/1",
        width = 1,
        height = 1,
        canonicalTags = emptyList(),
        rawTags = emptyList(),
        authorName = null,
        createdAtEpochMs = null,
    )
}
