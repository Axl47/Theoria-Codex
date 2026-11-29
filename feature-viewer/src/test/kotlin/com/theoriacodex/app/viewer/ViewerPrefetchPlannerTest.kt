package com.theoriacodex.app.viewer

import com.theoriacodex.domain.model.PIXIV_UGOIRA_MIME
import com.theoriacodex.app.viewer.state.ViewerEpisodeChoice
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerPageState
import com.theoriacodex.app.viewer.state.ViewerResolutionState
import com.theoriacodex.app.viewer.state.toViewerPageState
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerPrefetchPlannerTest {
    @Test
    fun `middle media schedules nearest right neighbors before nearest left neighbors`() {
        val pages = pages(mediaCounts = listOf(2, 3, 2))
        val flattened = pages.flatMap { page -> page.media.map { media -> media.key } }

        assertEquals(
            listOf(flattened[4], flattened[5], flattened[6], flattened[2], flattened[1], flattened[0]),
            planAdjacentViewerPrefetch(pages, current = flattened[3]),
        )
    }

    @Test
    fun `start and end windows stay bounded without including current media`() {
        val pages = pages(mediaCounts = listOf(2, 3, 2))
        val flattened = pages.flatMap { page -> page.media.map { media -> media.key } }

        assertEquals(flattened.slice(1..3), planAdjacentViewerPrefetch(pages, flattened.first()))
        assertEquals(
            listOf(flattened[5], flattened[4], flattened[3]),
            planAdjacentViewerPrefetch(pages, flattened.last()),
        )
        assertTrue(planAdjacentViewerPrefetch(pages, flattened.first()).none { it == flattened.first() })
    }

    @Test
    fun `unknown current identity produces no speculative work`() {
        val pages = pages(mediaCounts = listOf(2, 2))
        val unknown = ViewerMediaKey(PostId(SourceKey.PIXIV, "missing"), 0)

        assertTrue(planAdjacentViewerPrefetch(pages, current = unknown).isEmpty())
        assertTrue(planAdjacentViewerPrefetch(pages, current = null).isEmpty())
    }

    @Test
    fun `duplicate canonical media keys are returned only once`() {
        val original = pages(mediaCounts = listOf(2, 2))
        val repeatedPost = original.first().copy(
            media = original.first().media + original.last().media + original.last().media,
        )
        val current = repeatedPost.media.first().key

        val planned = planAdjacentViewerPrefetch(
            pages = listOf(repeatedPost),
            current = current,
            leftCount = 6,
            rightCount = 6,
        )

        assertEquals(planned.distinct(), planned)
        assertTrue(current !in planned)
    }

    @Test
    fun `videos are warmed only next to the current media while images keep the full window`() {
        val pages = pages(mediaCounts = listOf(1, 1, 1, 1, 1, 1, 1), videoPosts = setOf(0, 2, 4, 6))
        val flattened = pages.flatMap { page -> page.media.map { media -> media.key } }

        assertEquals(
            listOf(flattened[4], flattened[5], flattened[2], flattened[1]),
            planAdjacentViewerPrefetch(pages, current = flattened[3]),
        )
    }

    @Test
    fun `ugoira archives are warmed only next to the current media`() {
        val pages = pages(mediaCounts = listOf(1, 1, 1, 1, 1, 1, 1), ugoiraPosts = setOf(0, 2, 4, 6))
        val flattened = pages.flatMap { page -> page.media.map { media -> media.key } }

        assertEquals(
            listOf(flattened[4], flattened[5], flattened[2], flattened[1]),
            planAdjacentViewerPrefetch(pages, current = flattened[3]),
        )
    }

    @Test
    fun `only images next to the current media are marked for decoding`() {
        val pages = pages(mediaCounts = listOf(4, 1, 1), videoPosts = setOf(1))
        val flattened = pages.flatMap { page -> page.media.map { media -> media.key } }

        val action = viewerPrefetchAction(pages, current = flattened[3], swipeTarget = null)

        assertEquals(listOf(flattened[4], flattened[5], flattened[2], flattened[1], flattened[0]), action.requests.map { it.key })
        assertEquals(listOf(flattened[2]), action.requests.filter { it.decode }.map { it.key })
        assertEquals(listOf(1, 2, 1, 2, 3), action.requests.map { it.distance })
    }

    @Test
    fun `vertical reading looks further ahead, decodes full-width pages, and keeps videos to the next one`() {
        val pages = pages(mediaCounts = listOf(9, 1, 1), videoPosts = setOf(2))
        val flattened = pages.flatMap { page -> page.media.map { media -> media.key } }
        val widths = { page: ViewerPageState -> 1080.takeIf { page == pages[0] } }

        val vertical = viewerPrefetchAction(pages, current = flattened[2], swipeTarget = null, verticalPageWidthPx = widths)
        val paged = viewerPrefetchAction(pages, current = flattened[2], swipeTarget = null)

        assertEquals((3..8).map(flattened::get) + listOf(flattened[1], flattened[0]), vertical.requests.map { it.key })
        assertEquals((3..5).map(flattened::get) + listOf(flattened[1], flattened[0]), paged.requests.map { it.key })
        assertEquals(setOf(1080), vertical.requests.map { it.pageWidthPx }.toSet())
        assertEquals(setOf(null), paged.requests.map { it.pageWidthPx }.toSet())
        val atEnd = viewerPrefetchAction(pages, current = flattened[8], swipeTarget = null, verticalPageWidthPx = widths).requests
        assertEquals(listOf(flattened[9]), atEnd.take(1).map { it.key })
        assertEquals(null, atEnd.first().pageWidthPx)
        assertFalse(flattened[10] in atEnd.map { it.key })
    }

    @Test
    fun `a neighbor episode's request names the stream the player would pick, and late servers change it only when they change that pick (ADR 0229)`() {
        fun episodePages(labels: List<String>) = listOf("playing", "next").map { id ->
            val streams = labels.map { MediaStream("https://$it.test/$id.m3u8", it) }
            val episode = ImageRef(streams.first().url, null, null, streams = streams)
            Post(
                id = PostId(SourceKey.parseOrThrow("custom_aniyomi_1"), id), preview = episode, full = episode, media = listOf(episode),
                pageUrl = "https://example.test/$id", width = 1, height = 1, canonicalTags = emptyList(), rawTags = emptyList(),
                authorName = null, createdAtEpochMs = null,
            ).toViewerPageState(resolution = ViewerResolutionState())
        }
        fun nextLabel(labels: List<String>, choice: ViewerEpisodeChoice): String? {
            val pages = episodePages(labels)
            return viewerPrefetchAction(pages, pages[0].media[0].key, swipeTarget = null, episode = choice).requests.single().streamLabel
        }
        val picked = ViewerEpisodeChoice(streamLabel = "B")

        assertEquals("A", nextLabel(listOf("A"), picked))
        assertEquals("B", nextLabel(listOf("A", "B"), picked))
        assertEquals("A", nextLabel(listOf("A", "B"), ViewerEpisodeChoice()))
        assertEquals(null, viewerPrefetchAction(pages(listOf(1, 1)), pages(listOf(1, 1))[0].media[0].key, null, picked).requests.single().streamLabel)
    }

    private fun pages(
        mediaCounts: List<Int>,
        videoPosts: Set<Int> = emptySet(),
        ugoiraPosts: Set<Int> = emptySet(),
    ): List<ViewerPageState> {
        return mediaCounts.mapIndexed { postIndex, mediaCount ->
            val video = postIndex in videoPosts
            val ugoira = postIndex in ugoiraPosts
            val media = (0 until mediaCount).map { mediaIndex ->
                ImageRef(
                    url = "https://media.example/$postIndex-$mediaIndex." + if (video) "mp4" else "jpg",
                    localPath = null,
                    mime = when {
                        video -> "video/mp4"
                        ugoira -> PIXIV_UGOIRA_MIME
                        else -> "image/jpeg"
                    },
                )
            }
            Post(
                id = PostId(SourceKey.PIXIV, "post-$postIndex"),
                preview = media.first(),
                full = media.first(),
                media = media,
                pageUrl = "https://example.test/post-$postIndex",
                width = 100,
                height = 100,
                canonicalTags = emptyList(),
                rawTags = emptyList(),
                authorName = null,
                createdAtEpochMs = null,
            ).toViewerPageState(resolution = ViewerResolutionState())
        }
    }
}
