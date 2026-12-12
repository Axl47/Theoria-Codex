package com.theoriacodex.app.search

import com.theoriacodex.app.media.feedPreviewLocation
import com.theoriacodex.app.source.requestHeaders
import com.theoriacodex.app.viewer.VideoPlaybackRequest
import com.theoriacodex.app.viewer.feedPreviewPlayback
import com.theoriacodex.data.repository.ReadingPosition
import com.theoriacodex.data.repository.RecentPostSection
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.VideoVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FeedVideoLookaheadWindowTest {
    @Test fun `the window is the next cards past the screen in the scroll direction, nearest first, inside the feed (ADR 0263)`() {
        assertEquals(listOf(8, 9, 10, 11), feedLookaheadIndices(firstVisible = 4, lastVisible = 7, forward = true, size = 40))
        assertEquals(listOf(8, 9), feedLookaheadIndices(firstVisible = 4, lastVisible = 7, forward = true, size = 10))
        assertEquals(listOf(3, 2, 1, 0), feedLookaheadIndices(firstVisible = 4, lastVisible = 7, forward = false, size = 40))
        assertEquals(listOf(0), feedLookaheadIndices(firstVisible = 1, lastVisible = 4, forward = false, size = 40))
        assertEquals(emptyList<Int>(), feedLookaheadIndices(firstVisible = 0, lastVisible = 7, forward = true, size = 8))
    }

    @Test fun `the scroll direction follows the first visible card and its offset, so a reversal inside one tall card counts (ADR 0263)`() {
        val direction = FeedScrollDirection()

        val seen = listOf(0 to 0, 2 to 0, 2 to 0, 1 to 0, 1 to 0, 3 to 0, 3 to 40, 3 to 20, 3 to 20, 3 to 30).map(direction::forward)

        assertEquals(listOf(true, true, true, false, false, true, true, false, false, true), seen)
    }

    @Test fun `a card's look-ahead asks for the very request the card will play, at the network's rendition (ADR 0263)`() {
        val video = ImageRef(
            "https://cdn.example/full.mp4", null, "video/mp4",
            videoVariants = listOf(VideoVariant("https://cdn.example/small.mp4", height = 360), VideoVariant("https://cdn.example/full.mp4", height = 1080)),
        )
        val post = post(video)

        assertEquals(
            VideoPlaybackRequest(video.feedPreviewLocation(false)!!, SourceKey.GELBOORU.requestHeaders(), mime = "video/mp4"),
            feedCardVideoRequest(post, PostWatchPresentation(), metered = false),
        )
        assertEquals(video.feedPreviewLocation(true), feedCardVideoRequest(post, PostWatchPresentation(), metered = true)?.location)
        assertNull(feedCardVideoRequest(post(ImageRef("https://cdn.example/still.jpg", null, "image/jpeg")), PostWatchPresentation(), metered = false))
    }

    @Test fun `look-ahead builds the same normalized request as feed cards including adaptive MIME (ADR 0268)`() {
        val adaptive = ImageRef(
            "https://cdn.example/live?id=7", null, "application/vnd.apple.mpegurl",
            videoVariants = listOf(
                VideoVariant("https://cdn.example/small", height = 360, mime = "VIDEO/WEBM"),
                VideoVariant("https://cdn.example/live?id=7", height = 1080, mime = "application/vnd.apple.mpegurl"),
            ),
        )
        val post = post(adaptive)

        val unmetered = feedCardVideoRequest(post, PostWatchPresentation(), metered = false)
        assertEquals(adaptive.feedPreviewPlayback(SourceKey.GELBOORU, metered = false), unmetered)
        assertEquals("application/x-mpegURL", unmetered?.mime)
        assertEquals(
            adaptive.feedPreviewPlayback(SourceKey.GELBOORU, metered = true),
            feedCardVideoRequest(post, PostWatchPresentation(), metered = true),
        )
    }

    @Test fun `a gallery the user left on a later page looks ahead to the page its card shows (ADR 0263)`() {
        val first = ImageRef("https://cdn.example/first.mp4", null, "video/mp4")
        val second = ImageRef("https://cdn.example/second.mp4", null, "video/mp4")
        val still = ImageRef("https://cdn.example/third.jpg", null, "image/jpeg")
        val gallery = post(first).copy(media = listOf(first, second, still), mediaCount = 3)
        fun leftOn(page: Int) = PostWatchPresentation(positions = mapOf(gallery.id to ReadingPosition(gallery.id, RecentPostSection.WATCHED, page, 1L)))

        assertEquals("https://cdn.example/first.mp4", feedCardVideoRequest(gallery, PostWatchPresentation(), metered = false)?.location)
        assertEquals("https://cdn.example/second.mp4", feedCardVideoRequest(gallery, leftOn(2), metered = false)?.location)
        assertNull(feedCardVideoRequest(gallery, leftOn(3), metered = false))
    }

    private fun post(full: ImageRef) = Post(
        id = PostId(SourceKey.GELBOORU, "1"), preview = ImageRef("https://cdn.example/preview.jpg", null, "image/jpeg"), full = full,
        pageUrl = null, width = 1920, height = 1080, canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null,
    )
}
