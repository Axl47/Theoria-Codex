package com.theoriacodex.app.search

import com.theoriacodex.data.repository.FavoriteTagEntry
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaFilter
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.app.media.AnimatedDurationRange
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchVisibilityFiltersTest {
    @Test
    fun `mark inputs drop marks whose hide toggle is off so new likes keep the same key (ADR 0084)`() {
        val liked = setOf(PostId(SourceKey.PIXIV, "liked"))
        val saved = setOf(PostId(SourceKey.PIXIV, "saved"))
        val watched = setOf(PostId(SourceKey.PIXIV, "watched"))
        val retained = setOf(PostId(SourceKey.PIXIV, "retained"))
        val none = emptySet<PostId>()
        val showAll = SearchVisibilityFilters()
        assertEquals(
            showAll.markInputs(liked, saved, watched, retained),
            showAll.markInputs(liked + PostId(SourceKey.PIXIV, "b"), saved, watched, retained),
        )
        assertEquals(
            PostMarkInputs(none, none, none, none),
            showAll.markInputs(liked, saved, watched, retained),
        )
        assertEquals(
            PostMarkInputs(liked, none, none, retained),
            SearchVisibilityFilters(hideLiked = true).markInputs(liked, saved, watched, retained),
        )
        assertEquals(
            PostMarkInputs(none, saved, none, retained),
            SearchVisibilityFilters(hideSaved = true).markInputs(liked, saved, watched, retained),
        )
        assertEquals(
            PostMarkInputs(none, none, watched, retained),
            SearchVisibilityFilters(hideWatched = true).markInputs(liked, saved, watched, retained),
        )
    }

    @Test
    fun `watched liked seed stays visible until recommendations are dismissed (ADR 0077)`() {
        val seed = samplePost(id = "seed", source = SourceKey.PIXIV)
        val other = samplePost(id = "other", source = SourceKey.PIXIV)
        fun visible(retained: Set<PostId>) = filterSearchResults(
            results = listOf(seed, other),
            filters = SearchVisibilityFilters(hideLiked = true, hideSaved = true, hideWatched = true),
            likedPostIds = setOf(seed.id), savedPostIds = setOf(seed.id),
            watchedPostIds = setOf(seed.id, other.id), retainedLikedPostIds = retained,
        )
        assertEquals(listOf(seed), visible(setOf(seed.id)))
        assertEquals(emptyList<Post>(), visible(emptySet()))
    }

    @Test
    fun `pending like retains its automatic save without retaining unrelated saved posts (ADR 0077)`() {
        val pending = samplePost(id = "pending", source = SourceKey.PIXIV)
        val saved = samplePost(id = "saved", source = SourceKey.PIXIV)
        val filters = SearchVisibilityFilters(hideLiked = true, hideSaved = true)

        fun visible(retainedIds: Set<PostId>) = filterSearchResults(
            results = listOf(pending, saved),
            filters = filters,
            likedPostIds = emptySet(),
            savedPostIds = setOf(pending.id, saved.id),
            retainedLikedPostIds = retainedIds,
        )

        assertEquals(listOf(pending), visible(setOf(pending.id)))
        assertEquals(emptyList<Post>(), visible(emptySet()))
    }

    @Test
    fun `filterSearchResults hides animated-only misses and each marked kind only while its toggle is on`() {
        val video = samplePost(id = "video", source = SourceKey.RULE34VIDEO, fullMime = "video/mp4", fullUrl = "https://cdn.test/video.mp4")
        val savedVideo = samplePost(id = "saved-video", source = SourceKey.PIXIV, fullMime = "video/mp4", fullUrl = "https://cdn.test/saved-video.mp4")
        val still = samplePost(id = "still", source = SourceKey.NHENTAI)
        val liked = samplePost(id = "liked", source = SourceKey.GELBOORU)
        val saved = samplePost(id = "saved", source = SourceKey.AIBOORU)
        val watched = samplePost(id = "watched", source = SourceKey.GELBOORU)
        val all = listOf(video, savedVideo, still, liked, saved, watched)
        val expected = mapOf(
            SearchVisibilityFilters() to all,
            SearchVisibilityFilters(hideLiked = true) to all - liked,
            SearchVisibilityFilters(hideSaved = true) to all - savedVideo - saved,
            SearchVisibilityFilters(hideWatched = true) to all - watched,
            SearchVisibilityFilters(hideLiked = true, hideSaved = true) to listOf(video, still, watched),
            SearchVisibilityFilters(animatedOnly = true, hideLiked = true, hideSaved = true) to listOf(video),
        )

        assertEquals(
            expected.mapValues { (_, posts) -> posts.map { it.id } },
            expected.mapValues { (filters, _) ->
                filterSearchResults(
                    results = all,
                    filters = filters,
                    likedPostIds = setOf(liked.id),
                    savedPostIds = setOf(savedVideo.id, saved.id),
                    watchedPostIds = setOf(watched.id),
                ).map { it.id }
            },
        )
    }

    @Test
    fun `a still post tagged as animated passes the animated filter and an untagged one does not (ADR 0084)`() {
        val rawTagged = samplePost(id = "raw", source = SourceKey.GELBOORU).copy(rawTags = listOf("Animated_GIF"))
        val canonicalTagged = samplePost(id = "canonical", source = SourceKey.DANBOORU).copy(canonicalTags = listOf("video"))
        val untagged = samplePost(id = "untagged", source = SourceKey.GELBOORU).copy(rawTags = listOf("animal"))
        val plainTagged = samplePost(id = "plain", source = SourceKey.GELBOORU).copy(rawTags = listOf("animated"))

        val visible = filterSearchResults(
            results = listOf(rawTagged, canonicalTagged, untagged, plainTagged),
            filters = SearchVisibilityFilters(animatedOnly = true),
            likedPostIds = emptySet(),
            savedPostIds = emptySet(),
        )

        assertEquals(listOf(rawTagged.id, canonicalTagged.id, plainTagged.id), visible.map { it.id })
    }

    @Test
    fun `animated-only hides stills on the phone in every mode but an nhentai search (ADR 0008, 0080)`() {
        val still = samplePost(id = "still", source = SourceKey.GELBOORU)
        val video = samplePost(id = "video", source = SourceKey.GELBOORU, fullMime = "video/mp4", fullUrl = "https://cdn.test/video.mp4")
        val hidingModes = listOf(QueryMode.Unified) +
            (SourceKey.builtIns.filterNot { it == SourceKey.NHENTAI } + requireNotNull(SourceKey.parse("custom_example_com"))).map { QueryMode.Source(it) }
        assertEquals(12, hidingModes.size)
        hidingModes.forEach { mode ->
            val query = Query.newest(SourceKey.GELBOORU).copy(mode = mode, media = MediaFilter.ANIMATED)
            assertEquals(mode.toString(), listOf(video.id), listOf(still, video).keptByMedia(query).map { it.id })
        }
        val nhentai = Query.newest(SourceKey.NHENTAI).copy(media = MediaFilter.ANIMATED)
        assertEquals(listOf(still.id, video.id), listOf(still, video).keptByMedia(nhentai).map { it.id })
        val anyMedia = Query.newest(SourceKey.GELBOORU)
        assertEquals(listOf(still.id, video.id), listOf(still, video).keptByMedia(anyMedia).map { it.id })
    }

    @Test
    fun `a duration range keeps animated posts whose own or acquired length fits and hides stills and unknown lengths unless it is full (ADR 0084)`() {
        fun video(id: String, durationMs: Long? = null) =
            samplePost(id = id, source = SourceKey.RULE34VIDEO, fullMime = "video/mp4", fullUrl = "https://cdn.test/$id.mp4", durationMs = durationMs)
        val static = samplePost(id = "static", source = SourceKey.GELBOORU)
        val short = video("short", durationMs = 7_000L)
        val long = video("long", durationMs = 90_000L)
        val unknown = video("unknown")
        val acquired = video("acquired")
        val results = listOf(static, short, long, unknown, acquired)
        fun visible(range: AnimatedDurationRange) = filterSearchResults(
            results = results,
            filters = SearchVisibilityFilters(animatedDurationRange = range),
            likedPostIds = emptySet(),
            savedPostIds = emptySet(),
            knownDurationMsByPostId = mapOf(static.id to 7_000L, acquired.id to 15_000L),
        ).map { it.id }

        assertEquals(listOf(short.id, acquired.id), visible(AnimatedDurationRange(minBucket = 1, maxBucket = 4)))
        assertEquals(null, acquired.durationMs)
        assertEquals(results.map { it.id }, visible(AnimatedDurationRange.Full))
    }

    @Test
    fun `favoriteTagSections limits source mode to the active source`() {
        val sections = favoriteTagSections(
            mode = QueryMode.Source(SourceKey.GELBOORU),
            favoriteTags = listOf(
                FavoriteTagEntry(SourceKey.PIXIV, "sky"),
                FavoriteTagEntry(SourceKey.GELBOORU, "blue_hair"),
                FavoriteTagEntry(SourceKey.GELBOORU, listOf("cat_ears", "fox_ears")),
            ),
            sourceDisplayOrder = listOf(SourceKey.PIXIV, SourceKey.GELBOORU),
        )

        assertEquals(
            listOf(
                FavoriteTagSection(
                    source = SourceKey.GELBOORU,
                    entries = listOf(
                        FavoriteTagEntry(SourceKey.GELBOORU, "blue_hair"),
                        FavoriteTagEntry(SourceKey.GELBOORU, listOf("cat_ears", "fox_ears")),
                    ),
                )
            ),
            sections,
        )
    }

    @Test
    fun `favoriteTagSections groups unified favorites by search source order`() {
        val sections = favoriteTagSections(
            mode = QueryMode.Unified,
            favoriteTags = listOf(
                FavoriteTagEntry(SourceKey.RULE34VIDEO, "dance"),
                FavoriteTagEntry(SourceKey.PIXIV, "sky"),
                FavoriteTagEntry(SourceKey.NHENTAI, "english"),
            ),
            sourceDisplayOrder = listOf(
                SourceKey.GELBOORU,
                SourceKey.PIXIV,
                SourceKey.NHENTAI,
                SourceKey.RULE34VIDEO,
            ),
        )

        assertEquals(
            listOf(
                FavoriteTagSection(SourceKey.PIXIV, listOf(FavoriteTagEntry(SourceKey.PIXIV, "sky"))),
                FavoriteTagSection(SourceKey.NHENTAI, listOf(FavoriteTagEntry(SourceKey.NHENTAI, "english"))),
                FavoriteTagSection(SourceKey.RULE34VIDEO, listOf(FavoriteTagEntry(SourceKey.RULE34VIDEO, "dance"))),
            ),
            sections,
        )
    }

    private fun samplePost(
        id: String,
        source: SourceKey,
        fullMime: String = "image/jpeg",
        fullUrl: String = "https://cdn.test/$id.jpg",
        durationMs: Long? = null,
    ): Post {
        val preview = ImageRef(
            url = "https://cdn.test/$id-preview.jpg",
            localPath = null,
            mime = "image/jpeg",
        )
        val full = ImageRef(
            url = fullUrl,
            localPath = null,
            mime = fullMime,
        )
        return Post(
            id = PostId(source = source, sourcePostId = id),
            preview = preview,
            full = full,
            media = listOf(full),
            pageUrl = null,
            width = null,
            height = null,
            canonicalTags = emptyList(),
            rawTags = emptyList(),
            authorName = null,
            createdAtEpochMs = null,
            title = null,
            durationMs = durationMs,
        )
    }
}
