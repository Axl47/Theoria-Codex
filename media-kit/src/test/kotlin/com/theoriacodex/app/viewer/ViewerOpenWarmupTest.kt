package com.theoriacodex.app.viewer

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

    @Test fun `a press never warms a stand-in clip the Viewer will replace, and warms a final video at the user's quality (ADR 0229)`() = runTest {
        val warmed = mutableListOf<String>()
        val warmup = warmup(warmed)

        warmup.onPress(post(SourceKey.RULE34VIDEO, media = listOf(clip)))
        warmup.onPress(post(SourceKey.RULE34VIDEO, media = listOf(full)).copy(full = full))
        advanceUntilIdle()

        assertEquals(listOf("https://cdn.test/full-480.mp4"), warmed)
    }

    @Test fun `with no saved page a press warms only a video the Viewer opens on, never one later in a gallery (ADR 0229)`() = runTest {
        val warmed = mutableListOf<String>()
        val warmup = warmup(warmed)

        warmup.onPress(post(SourceKey.PIXIV, media = listOf(image, full)))
        warmup.onPress(post(SourceKey.DANBOORU, media = emptyList()).copy(full = full))
        advanceUntilIdle()

        assertEquals(listOf("https://cdn.test/full-480.mp4"), warmed)
    }

    @Test fun `a press also warms the page a saved reading position resumes on (ADR 0229)`() = runTest {
        val warmed = mutableListOf<String>()
        val warmup = warmup(warmed, savedPages = { listOf(1, 7) })

        warmup.onPress(post(SourceKey.PIXIV, media = listOf(image, full)))
        advanceUntilIdle()
        assertEquals(listOf("https://cdn.test/full-480.mp4"), warmed)

        warmed.clear()
        warmup.onPress(post(SourceKey.PIXIV, media = listOf(clip, full)))
        advanceUntilIdle()
        assertEquals(listOf("https://cdn.test/full-480.mp4", "https://cdn.test/preview.mp4"), warmed)

        warmed.clear()
        warmup(warmed, savedPages = { error("unreadable") }).onPress(post(SourceKey.PIXIV, media = listOf(clip, full)))
        advanceUntilIdle()
        assertEquals(listOf("https://cdn.test/preview.mp4"), warmed)
    }

    private fun TestScope.warmup(warmed: MutableList<String>, savedPages: () -> List<Int> = { emptyList() }) = ViewerOpenWarmup(
        mediaLookup = { MediaLookupSources(expiringLinks = setOf(SourceKey.RULE34VIDEO, SourceKey.DANBOORU), omittedPages = emptySet()) },
        quality = { VideoQuality.DATA_SAVER },
        capture = { { request -> warmed += request.location } },
        savedPages = { savedPages() },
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
