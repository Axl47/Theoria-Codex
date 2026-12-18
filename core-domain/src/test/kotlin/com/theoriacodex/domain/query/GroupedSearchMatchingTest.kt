package com.theoriacodex.domain.query

import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.PostTaxonomyTerm
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SearchTermGroup
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.tags.sourceTagsMatch
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class GroupedSearchMatchingTest {
    @Test
    fun `search matches tags in its own spelling, which recommendation normalization would change (ADR 0003)`() {
        fun matches(source: SourceKey, tag: String, term: String) = Post(
            id = PostId(source, "1"), preview = ImageRef("https://example.com/1.jpg", null, "image/jpeg"),
            full = null, pageUrl = null, width = null, height = null, canonicalTags = emptyList(),
            rawTags = listOf(tag), authorName = null, createdAtEpochMs = 0,
        ).let(IncludeTermMatcher(Query(QueryMode.Unified, listOf(SearchTermGroup.single(SearchTerm(term))), emptyList(), SortMode.NEWEST, null, null))::matches)

        assertEquals(
            listOf(true, false, false),
            listOf(
                matches(SourceKey.PIXIV, "Blue_Hair", "blue hair"),
                matches(SourceKey.PIXIV, "ｍｉｋｕ", "miku"),
                matches(SourceKey.GELBOORU, "-cat", "cat"),
            ),
        )
    }

    @Test
    fun `one matcher per query counts the groups each post matches as a term-by-term scan does (ADR 0121)`() {
        val random = Random(1125)
        val spellings = listOf("blue_hair", "Blue Hair", " blue  hair ", "BLUE_HAIR", "cat", "Cat", "cat_ears", "&amp;", "&", "ｍｉｋｕ", "miku", "", " ")
        val sources = listOf(SourceKey.GELBOORU, SourceKey.PIXIV, SourceKey.HITOMI, SourceKey.DANBOORU)
        val namespaces = listOf(null, "artist", "tag")
        fun term() = SearchTerm(spellings.random(random), SearchFacet.entries.random(random), namespaces.random(random))
        fun reference(post: Post, term: SearchTerm): Boolean {
            val taxonomy = post.taxonomy.any {
                it.facet == term.facet && it.sourceNamespace == term.sourceNamespace && sourceTagsMatch(post.id.source, it.value, term.value)
            }
            if (taxonomy) return true
            if (term.facet != SearchFacet.TAG || term.sourceNamespace != null) return false
            return (post.canonicalTags + post.rawTags).any { sourceTagsMatch(post.id.source, it, term.value) }
        }
        repeat(500) { round ->
            val post = Post(
                id = PostId(sources.random(random), "$round"), preview = ImageRef("https://example.com/1.jpg", null, "image/jpeg"),
                full = null, pageUrl = null, width = null, height = null,
                canonicalTags = List(random.nextInt(4)) { spellings.random(random) },
                rawTags = List(random.nextInt(4)) { spellings.random(random) },
                authorName = null, createdAtEpochMs = 0,
                taxonomy = List(random.nextInt(4)) {
                    PostTaxonomyTerm(spellings.random(random), SearchFacet.entries.random(random), namespaces.random(random))
                },
            )
            val groups = List(random.nextInt(4)) {
                val shape = term()
                SearchTermGroup(List(1 + random.nextInt(3)) { shape.copy(value = spellings.random(random)) })
            }
            val query = Query(QueryMode.Unified, groups, emptyList(), SortMode.NEWEST, null, null)
            assertEquals(
                "$post\n$query",
                groups.count { group -> group.terms.any { reference(post, it) } },
                IncludeTermMatcher(query).matchedGroups(post),
            )
        }
    }
}
