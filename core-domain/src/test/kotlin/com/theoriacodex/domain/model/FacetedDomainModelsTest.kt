package com.theoriacodex.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FacetedDomainModelsTest {
    @Test
    fun `legacy query labels upgrade to portable general terms`() {
        val query = Query(
            mode = QueryMode.Unified,
            includeTags = listOf("landscape"),
            excludeTags = listOf("comic"),
            sort = SortMode.NEWEST,
            dateRange = null,
            minScore = null,
        )

        assertEquals(listOf(SearchTerm("landscape")), query.includeTerms)
        assertEquals(listOf(SearchTerm("comic")), query.excludeTerms)
        assertTrue(query.includeTerms.single().isPortableGeneralTag)
    }

    @Test
    fun `typed query terms retain facets while exposing plain labels`() {
        val query = Query(
            mode = QueryMode.Source(SourceKey.NHENTAI),
            includeTerms = listOf(
                SearchTerm("najar", facet = SearchFacet.ARTIST, sourceNamespace = "artist"),
                SearchTerm("x-ray", facet = SearchFacet.TAG, sourceNamespace = "female"),
            ),
            excludeTerms = listOf(
                SearchTerm("the idolmaster", facet = SearchFacet.SERIES, sourceNamespace = "parody"),
            ),
            sort = SortMode.NEWEST,
            dateRange = null,
            minScore = null,
        )

        assertEquals(listOf("najar", "x-ray"), query.includeTags)
        assertEquals(listOf("the idolmaster"), query.excludeTags)
        assertFalse(query.includeTerms.first().isPortableGeneralTag)
    }

    @Test
    fun `portable unified projection keeps only tag terms without a namespace`() {
        val query = Query(
            mode = QueryMode.Unified,
            includeTerms = listOf(
                SearchTerm("landscape"),
                SearchTerm("najar", SearchFacet.ARTIST, "artist"),
                SearchTerm("x-ray", SearchFacet.TAG, "female"),
            ),
            excludeTerms = listOf(
                SearchTerm("lowres"),
                SearchTerm("rei ayanami", SearchFacet.CHARACTER, "character"),
            ),
            sort = SortMode.NEWEST,
            dateRange = null,
            minScore = null,
        )

        val portable = query.portableTermsForUnified()

        assertEquals(listOf(SearchTerm("landscape")), portable.includeTerms)
        assertEquals(listOf(SearchTerm("lowres")), portable.excludeTerms)
    }

    @Test
    fun `legacy post metadata projects into typed compatibility fields`() {
        val creator = CreatorProfile(
            source = SourceKey.PIXIV,
            displayName = "Artist",
            profileId = "42",
        )
        val post = Post(
            id = PostId(SourceKey.PIXIV, "1"),
            preview = ImageRef(url = "preview", localPath = null, mime = "image/jpeg"),
            full = null,
            pageUrl = null,
            width = null,
            height = null,
            canonicalTags = listOf("landscape", "portrait"),
            rawTags = listOf("landscape", "portrait"),
            authorName = creator.displayName,
            createdAtEpochMs = null,
            creatorProfile = creator,
        )

        assertEquals(
            listOf(PostTaxonomyTerm("landscape"), PostTaxonomyTerm("portrait")),
            post.taxonomy,
        )
        assertEquals(listOf(creator), post.creatorProfiles)
        assertFalse(post.preview.isAnimated)
    }
}
