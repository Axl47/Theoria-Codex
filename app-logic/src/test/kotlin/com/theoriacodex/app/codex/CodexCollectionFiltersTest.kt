package com.theoriacodex.app.codex

import com.theoriacodex.app.media.AnimatedDurationRange
import com.theoriacodex.domain.model.CodexLanguageFilter
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.PostTaxonomyTerm
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.theoriacodex.domain.model.foldedByFile

class CodexCollectionFiltersTest {
    @Test
    fun `source animated and duration filters compose without reordering posts`() {
        val pixivStatic = post(SourceKey.PIXIV, "static")
        val pixivShort = post(SourceKey.PIXIV, "short", animated = true, durationMs = 8_000L)
        val pixivLong = post(SourceKey.PIXIV, "long", animated = true, durationMs = 90_000L)
        val hitomiShort = post(SourceKey.HITOMI, "other", animated = true, durationMs = 8_000L)

        val visible = filterCodexCollectionPosts(
            posts = listOf(pixivStatic, pixivShort, pixivLong, hitomiShort),
            filters = CodexCollectionFilters(
                animatedOnly = true,
                animatedDurationRange = AnimatedDurationRange(minBucket = 1, maxBucket = 2),
                source = SourceKey.PIXIV,
            ),
        )

        assertEquals(listOf(pixivShort), visible)
    }

    @Test
    fun `a filter shows the folded copy that passes it instead of hiding the picture (ADR 0248)`() {
        val file = "0123456789abcdef0123456789abcdef"
        val still = post(SourceKey.PIXIV, "still").copy(contentHash = file)
        val moving = post(SourceKey.GELBOORU, "moving", animated = true, durationMs = 8_000L, tags = listOf("english")).copy(contentHash = file)
        val cards = listOf(still, moving).foldedByFile()

        fun shown(filters: CodexCollectionFilters) = filterCodexCollectionPosts(cards.under(filters), filters)

        assertEquals(listOf(still), shown(CodexCollectionFilters()))
        assertEquals(listOf(still), shown(CodexCollectionFilters(source = SourceKey.PIXIV)))
        listOf(
            CodexCollectionFilters(animatedOnly = true),
            CodexCollectionFilters(animatedDurationRange = AnimatedDurationRange(minBucket = 1, maxBucket = 2)),
            CodexCollectionFilters(source = SourceKey.GELBOORU),
            CodexCollectionFilters(language = CodexLanguageFilter.ENGLISH),
        ).forEach { filters -> assertEquals(listOf(moving), shown(filters)) }
        assertEquals(emptyList<Post>(), shown(CodexCollectionFilters(animatedOnly = true, source = SourceKey.PIXIV)))

        val long = moving.copy(id = PostId(SourceKey.GELBOORU, "long"), durationMs = 90_000L)
        val range = CodexCollectionFilters(animatedDurationRange = AnimatedDurationRange(minBucket = 1, maxBucket = 2))
        assertEquals(listOf(moving), listOf(long, moving).foldedByFile().under(range))
    }

    @Test
    fun `language matches typed taxonomy and canonical tags from any source`() {
        val typedEnglish = post(
            SourceKey.HITOMI,
            "typed",
            taxonomy = listOf(PostTaxonomyTerm("english", SearchFacet.LANGUAGE, "language")),
        )
        val legacyEnglish = post(SourceKey.NHENTAI, "legacy", tags = listOf("english"))
        val booruEnglish = post(SourceKey.GELBOORU, "booru", tags = listOf("english"))
        val japanese = post(SourceKey.NHENTAI, "japanese", tags = listOf("japanese"))

        val visible = filterCodexCollectionPosts(
            posts = listOf(typedEnglish, legacyEnglish, booruEnglish, japanese),
            filters = CodexCollectionFilters(language = CodexLanguageFilter.ENGLISH),
        )

        assertEquals(listOf(typedEnglish, legacyEnglish, booruEnglish), visible)
    }

    @Test
    fun `full color accepts source normalized tags from any source`() {
        val nhentai = post(SourceKey.NHENTAI, "nh", tags = listOf("full_color"))
        val hitomi = post(
            SourceKey.HITOMI,
            "hitomi",
            taxonomy = listOf(PostTaxonomyTerm("Full Color")),
        )
        val pixiv = post(SourceKey.PIXIV, "pixiv", tags = listOf("full color"))
        val monochrome = post(SourceKey.PIXIV, "mono", tags = listOf("monochrome"))

        val visible = filterCodexCollectionPosts(
            posts = listOf(nhentai, hitomi, pixiv, monochrome),
            filters = CodexCollectionFilters(fullColorOnly = true),
        )

        assertEquals(listOf(nhentai, hitomi, pixiv), visible)
    }

    @Test
    fun `language chips are offered when a post carries a language`() {
        val typed = post(
            requireNotNull(SourceKey.parse("custom_booru_example")),
            "typed",
            taxonomy = listOf(PostTaxonomyTerm("english", SearchFacet.LANGUAGE, "language")),
        )
        val savedBeforeTaxonomy = post(SourceKey.NHENTAI, "old", tags = listOf("japanese"))
        val booru = post(SourceKey.GELBOORU, "booru", tags = listOf("English"))
        val untagged = post(SourceKey.PIXIV, "untagged", tags = listOf("landscape", "english_text"))

        assertTrue(supportsCodexLanguageFilter(listOf(untagged, typed)))
        assertTrue(supportsCodexLanguageFilter(listOf(savedBeforeTaxonomy)))
        assertTrue(supportsCodexLanguageFilter(listOf(booru)))
        assertFalse(supportsCodexLanguageFilter(listOf(untagged)))
    }

    @Test
    fun `full color chip is offered when a post carries the full color tag`() {
        val gelbooru = post(SourceKey.GELBOORU, "color", tags = listOf("full_color"), taxonomy = emptyList())
        val pixiv = post(SourceKey.PIXIV, "mono", tags = listOf("monochrome"))

        assertTrue(supportsCodexFullColorFilter(listOf(pixiv, gelbooru)))
        assertFalse(supportsCodexFullColorFilter(listOf(pixiv)))
    }

    private fun post(
        source: SourceKey,
        id: String,
        animated: Boolean = false,
        durationMs: Long? = null,
        tags: List<String> = emptyList(),
        taxonomy: List<PostTaxonomyTerm> = tags.map(::PostTaxonomyTerm),
    ): Post {
        val full = ImageRef(
            url = "https://example.test/$id.${if (animated) "mp4" else "jpg"}",
            localPath = null,
            mime = if (animated) "video/mp4" else "image/jpeg",
        )
        return Post(
            id = PostId(source, id),
            preview = full,
            full = full,
            media = listOf(full),
            pageUrl = null,
            width = null,
            height = null,
            canonicalTags = tags,
            rawTags = tags,
            authorName = null,
            createdAtEpochMs = null,
            durationMs = durationMs,
            taxonomy = taxonomy,
        )
    }

    @org.junit.Test
    fun `an inactive filter returns the same list without copying it`() {
        val posts = listOf(post(SourceKey.PIXIV, "first"), post(SourceKey.GELBOORU, "second"))
        org.junit.Assert.assertSame(posts, filterCodexCollectionPosts(posts, CodexCollectionFilters()))
    }
}
