package com.theoriacodex.app.codex

import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Test

class CodexSearchSourceOptionsTest {
    @Test
    fun `source options include only available sources represented in codex posts`() {
        val posts = listOf(
            post(source = SourceKey.GELBOORU, sourcePostId = "g1"),
            post(source = SourceKey.PIXIV, sourcePostId = "p1"),
            post(source = SourceKey.GELBOORU, sourcePostId = "g2"),
            post(source = SourceKey.IWARA, sourcePostId = "i1"),
        )

        val options = codexSearchSourceOptions(
            posts = posts,
            availableSources = setOf(SourceKey.PIXIV, SourceKey.GELBOORU),
        )

        assertEquals(
            listOf(
                CodexSearchSourceOption(source = SourceKey.GELBOORU, postCount = 2),
                CodexSearchSourceOption(source = SourceKey.PIXIV, postCount = 1),
            ),
            options,
        )
    }

    @Test
    fun `codex search tag options keep the selected source and sort by post count then name`() {
        val cases = listOf(
            listOf(
                post(SourceKey.PIXIV, "p1", listOf("sky", "blue sky")),
                post(SourceKey.GELBOORU, "g1", listOf("gelbooru only")),
            ) to listOf("blue sky" to 1, "sky" to 1),
            listOf(
                post(SourceKey.PIXIV, "p1", listOf("sky", "blue sky")),
                post(SourceKey.PIXIV, "p2", listOf("sky", "portrait")),
                post(SourceKey.PIXIV, "p3", listOf("portrait")),
            ) to listOf("portrait" to 2, "sky" to 2, "blue sky" to 1),
            listOf(
                post(SourceKey.PIXIV, "p1", listOf("zeta", "alpha", "beta")),
                post(SourceKey.PIXIV, "p2", listOf("zeta", "alpha")),
                post(SourceKey.PIXIV, "p3", listOf("beta")),
            ) to listOf("alpha" to 2, "beta" to 2, "zeta" to 2),
        )

        cases.forEach { (posts, expected) ->
            assertEquals(
                expected.map { (tag, count) -> CodexSearchTagOption(tag = tag, count = count) },
                codexSearchTagOptions(posts = posts, source = SourceKey.PIXIV),
            )
        }
    }

    @Test
    fun `codex search tag options dedupes source aware duplicate tags within one post`() {
        val posts = listOf(
            post(
                source = SourceKey.GELBOORU,
                sourcePostId = "g1",
                tags = listOf("blue sky", "blue_sky", "zeta"),
            ),
            post(
                source = SourceKey.GELBOORU,
                sourcePostId = "g2",
                tags = listOf("blue_sky"),
            ),
        )

        val options = codexSearchTagOptions(
            posts = posts,
            source = SourceKey.GELBOORU,
        )

        assertEquals(
            listOf(
                CodexSearchTagOption(tag = "blue sky", count = 2),
                CodexSearchTagOption(tag = "zeta", count = 1),
            ),
            options,
        )
    }

    @Test
    fun `codex search tag options ignores blank and negative tags`() {
        val posts = listOf(
            post(
                source = SourceKey.PIXIV,
                sourcePostId = "p1",
                tags = listOf("", "   ", "-blocked", "valid"),
            ),
        )

        val options = codexSearchTagOptions(
            posts = posts,
            source = SourceKey.PIXIV,
        )

        assertEquals(listOf(CodexSearchTagOption(tag = "valid", count = 1)), options)
    }

    @Test
    fun `search terms keep types apart and ignore other sources`() {
        val artist = com.theoriacodex.domain.model.PostTaxonomyTerm("mika", com.theoriacodex.domain.model.SearchFacet.ARTIST)
        val tag = com.theoriacodex.domain.model.PostTaxonomyTerm("mika")
        val posts = listOf(
            post(SourceKey.PIXIV, "1").copy(taxonomy = listOf(artist, tag)),
            post(SourceKey.PIXIV, "2").copy(taxonomy = listOf(artist, com.theoriacodex.domain.model.PostTaxonomyTerm("-blocked"))),
            post(SourceKey.GELBOORU, "3").copy(taxonomy = listOf(tag)),
        )

        val terms = codexSearchTerms(posts, SourceKey.PIXIV)

        assertEquals(
            listOf(artist.toSearchTerm() to 2, tag.toSearchTerm() to 1),
            terms.options.map { it.term to it.count },
        )
        assertEquals(listOf("1", "2"), terms.posts.map(CodexDrawPost::sourcePostId))
    }

    @Test
    fun `a draw takes every tag from one post and respects the amount`() {
        val first = CodexDrawPost("1", listOf("a", "b", "c").map { com.theoriacodex.domain.model.SearchTerm(it) })
        val second = CodexDrawPost("2", listOf("x", "y").map { com.theoriacodex.domain.model.SearchTerm(it) })
        repeat(20) { seed ->
            val draw = requireNotNull(drawCodexTerms(listOf(first, second), 2, kotlin.random.Random(seed)))
            val owner = listOf(first, second).single { it.sourcePostId == draw.sourcePostId }
            assertEquals(2, draw.terms.size)
            assertEquals(true, owner.terms.containsAll(draw.terms))
        }
        assertEquals(null, drawCodexTerms(emptyList(), 2))
    }

    private fun post(
        source: SourceKey,
        sourcePostId: String,
        tags: List<String> = emptyList(),
    ): Post {
        return Post(
            id = PostId(source = source, sourcePostId = sourcePostId),
            preview = ImageRef(url = null, localPath = null, mime = null),
            full = null,
            media = emptyList(),
            pageUrl = null,
            width = null,
            height = null,
            canonicalTags = tags,
            rawTags = tags,
            authorName = null,
            createdAtEpochMs = null,
        )
    }
}
