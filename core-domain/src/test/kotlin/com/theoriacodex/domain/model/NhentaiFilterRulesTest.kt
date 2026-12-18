package com.theoriacodex.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NhentaiFilterRulesTest {
    @Test
    fun `a language is read from the language facet under any namespace, or from a plain tag`() {
        assertEquals(NhentaiLanguageFilter.ENGLISH, SearchTerm("English", SearchFacet.LANGUAGE, "language").nhentaiLanguageFilter)
        assertEquals(NhentaiLanguageFilter.CHINESE, SearchTerm("chinese", SearchFacet.LANGUAGE, "other").nhentaiLanguageFilter)
        assertEquals(NhentaiLanguageFilter.JAPANESE, SearchTerm("japanese", SearchFacet.TAG).nhentaiLanguageFilter)
        assertNull(SearchTerm("japanese", SearchFacet.TAG, "tag").nhentaiLanguageFilter)
        assertNull(SearchTerm("korean", SearchFacet.LANGUAGE).nhentaiLanguageFilter)
    }

    @Test
    fun `a gallery id is the one plain number left beside the filters`() {
        val id = SearchTerm("634609", SearchFacet.TAG)
        val filters = listOf(SearchTerm("english", SearchFacet.LANGUAGE), SearchTerm("Full_Color", SearchFacet.TAG, "tag"))

        assertEquals("634609", query(filters + id).directNhentaiGalleryId())
        assertNull(query(filters).directNhentaiGalleryId())
        assertNull(query(listOf(id, SearchTerm("1", SearchFacet.TAG))).directNhentaiGalleryId())
        assertNull(query(listOf(SearchTerm("634609", SearchFacet.TAG, "tag"))).directNhentaiGalleryId())
        assertNull(query(listOf(id), exclude = listOf(SearchTerm("x", SearchFacet.TAG))).directNhentaiGalleryId())
    }

    private fun query(include: List<SearchTerm>, exclude: List<SearchTerm> = emptyList()) = Query(
        mode = QueryMode.Unified,
        includeTerms = include,
        excludeTerms = exclude,
        sort = SortMode.NEWEST,
        dateRange = null,
        minScore = null,
    )
}
