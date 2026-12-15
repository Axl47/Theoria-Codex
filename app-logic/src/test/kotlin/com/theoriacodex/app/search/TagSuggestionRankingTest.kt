package com.theoriacodex.app.search

import com.theoriacodex.data.repository.SearchedTagKey
import com.theoriacodex.domain.adapter.FacetedSearchScope
import com.theoriacodex.domain.adapter.FacetedTagSuggestion
import com.theoriacodex.domain.adapter.TagSuggestion
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Test

class TagSuggestionRankingTest {
    @Test
    fun `exact and prefix relevance beat incomparable counts (ADR 0083)`() {
        val ranked = rankTagSuggestions(
            suggestions = listOf(
                suggestion("wildcat", count = 1_000_000),
                suggestion("catgirl", count = 50),
                suggestion("cat", count = null),
            ),
            prefix = "cat",
            limit = 10,
        )

        assertEquals(listOf("cat", "catgirl", "wildcat"), ranked.map(TagSuggestion::text))
    }

    @Test
    fun `alternate text matches while native provider value is retained`() {
        val pixiv = suggestion(text = "初音ミク", alternateText = "Hatsune Miku")

        assertEquals(listOf(pixiv), rankTagSuggestions(listOf(pixiv), "hatsune", 10))
        assertEquals("初音ミク", rankTagSuggestions(listOf(pixiv), "miku", 10).single().text)
    }

    @Test
    fun `searched tags rank by closeness, then search count, merging spellings within the sources in scope (ADR 0083)`() {
        val counts = mapOf(
            SearchedTagKey(SourceKey.PIXIV, SearchTerm("Animation")) to 2L,
            SearchedTagKey(SourceKey.GELBOORU, SearchTerm("animation")) to 5L,
            SearchedTagKey(SourceKey.GELBOORU, SearchTerm("animal_ears")) to 3L,
            SearchedTagKey(SourceKey.GELBOORU, SearchTerm("fan_art")) to 9L,
            SearchedTagKey(SourceKey.GELBOORU, SearchTerm("an")) to 1L,
            SearchedTagKey(SourceKey.DANBOORU, SearchTerm("anime")) to 99L,
        )
        val sources = setOf(SourceKey.PIXIV, SourceKey.GELBOORU)

        assertEquals(
            listOf("an", "animation", "animal_ears", "fan_art"),
            rankSearchedTags(counts, sources, "an", limit = 10) { true }.map(SearchTerm::value),
        )
        assertEquals(listOf(SearchTerm("Animation")), rankSearchedTags(counts, setOf(SourceKey.PIXIV), "AN", limit = 10) { true })
        assertEquals(emptyList<SearchTerm>(), rankSearchedTags(counts, sources, " ", limit = 10) { true })
    }

    @Test
    fun `searched terms keep their type, rank per type and follow the scope (ADR 0083)`() {
        val artist = SearchTerm("mika", SearchFacet.ARTIST, "artist")
        val female = SearchTerm("milf", SearchFacet.TAG, "female")
        val counts = mapOf(
            SearchedTagKey(SourceKey.HITOMI, artist) to 4L,
            SearchedTagKey(SourceKey.HITOMI, SearchTerm("mika")) to 1L,
            SearchedTagKey(SourceKey.HITOMI, SearchTerm("Mika", sourceNamespace = "tag")) to 2L,
            SearchedTagKey(SourceKey.HITOMI, female) to 3L,
        )
        fun rank(scope: FacetedSearchScope) = rankSearchedTags(counts, setOf(SourceKey.HITOMI), "mi", 10, scope::accepts)

        assertEquals(listOf(artist, SearchTerm("Mika", sourceNamespace = "tag"), female), rank(FacetedSearchScope.All))
        assertEquals(listOf(artist), rank(FacetedSearchScope(SearchFacet.ARTIST, "artist")))
        assertEquals(listOf(female), rank(FacetedSearchScope(SearchFacet.TAG, "female")))
        assertEquals(listOf(SearchTerm("Mika", sourceNamespace = "tag")), rank(FacetedSearchScope(SearchFacet.TAG, "tag")))
    }

    @Test
    fun `spellings of one searched tag add up, so it outranks a tag searched more than either spelling (ADR 0083, 0279)`() {
        val counts = mapOf(
            SearchedTagKey(SourceKey.PIXIV, SearchTerm("wolf")) to 2L,
            SearchedTagKey(SourceKey.PIXIV, SearchTerm("Wolf")) to 2L,
            SearchedTagKey(SourceKey.PIXIV, SearchTerm("wolverine")) to 3L,
        )

        assertEquals(
            listOf("wolf", "wolverine"),
            rankSearchedTags(counts, setOf(SourceKey.PIXIV), "wol", limit = 10) { true }.map(SearchTerm::value),
        )
    }

    @Test
    fun `equal-count spellings of one tag pick the same spelling in any map order`() {
        val spellings = listOf(
            SearchedTagKey(SourceKey.GELBOORU, SearchTerm("Wolf")) to 1L,
            SearchedTagKey(SourceKey.GELBOORU, SearchTerm("wolf", sourceNamespace = "tag")) to 1L,
            SearchedTagKey(SourceKey.GELBOORU, SearchTerm("wolf", sourceNamespace = "")) to 1L,
            SearchedTagKey(SourceKey.GELBOORU, SearchTerm("wolf")) to 1L,
            SearchedTagKey(SourceKey.GELBOORU, SearchTerm("Wolf", sourceNamespace = "tag")) to 1L,
            SearchedTagKey(SourceKey.GELBOORU, SearchTerm("wolf", SearchFacet.ARTIST, "artist")) to 1L,
        )

        listOf(spellings, spellings.reversed()).forEach { ordered ->
            fun rank(limit: Int) = rankSearchedTags(ordered.toMap(), setOf(SourceKey.GELBOORU), "wo", limit) { true }
            assertEquals(listOf(SearchTerm("wolf"), SearchTerm("wolf", SearchFacet.ARTIST, "artist")), rank(10))
            assertEquals(listOf(SearchTerm("wolf")), rank(1))
        }
    }

    @Test
    fun `null-count provider order is stable (ADR 0083)`() {
        val providerOrder = listOf(suggestion("blue archive"), suggestion("blue eyes"))

        assertEquals(providerOrder, rankTagSuggestions(providerOrder, "blue", 10))
    }

    @Test
    fun `unified ranking interleaves providers within each relevance band (ADR 0083)`() {
        val ranked = rankUnifiedTagSuggestions(
            suggestionsBySource = listOf(
                SourceKey.GELBOORU to listOf(suggestion("blue_hair", 100), suggestion("blue_eyes", 90)),
                SourceKey.PIXIV to listOf(suggestion("blue archive"), suggestion("blue sky")),
            ),
            prefix = "blue",
            limit = 4,
        )

        assertEquals(
            listOf("blue_hair", "blue archive", "blue_eyes", "blue sky"),
            ranked.map(TagSuggestion::text),
        )
        val banded = rankUnifiedTagSuggestions(
            suggestionsBySource = listOf(
                SourceKey.GELBOORU to listOf(suggestion("blue_hair", 100), suggestion("cat_blue", 90)),
                SourceKey.PIXIV to listOf(suggestion("light blue"), suggestion("blue")),
            ),
            prefix = "blue",
            limit = 4,
        )
        assertEquals(listOf("blue", "blue_hair", "cat_blue", "light blue"), banded.map(TagSuggestion::text))
    }

    @Test
    fun `trending interleave preserves provider order without cross-source count bias`() {
        val combined = interleaveTagSuggestions(
            suggestionsBySource = listOf(
                SourceKey.GELBOORU to listOf(suggestion("gel_one", 1000), suggestion("gel_two", 900)),
                SourceKey.PIXIV to listOf(suggestion("pixiv_one"), suggestion("pixiv_two")),
            ),
            limit = 4,
        )

        assertEquals(
            listOf("gel_one", "pixiv_one", "gel_two", "pixiv_two"),
            combined.map(TagSuggestion::text),
        )
    }

    @Test
    fun `blank input sorts known counts descending before limiting and preserves ties`() {
        val suggestions = listOf(
            suggestion("unknown first"),
            suggestion("small", 2),
            suggestion("popular first", 100),
            suggestion("popular second", 100),
            suggestion("zero", 0),
            suggestion("unknown second"),
        )

        assertEquals(
            listOf("popular first", "popular second", "small", "zero", "unknown first", "unknown second"),
            rankTagSuggestions(suggestions, "", 10).map(TagSuggestion::text),
        )
        assertEquals(
            listOf("popular first", "popular second"),
            rankTagSuggestions(suggestions, "", 2).map(TagSuggestion::text),
        )
    }

    @Test
    fun `featured facets sort by count and retain provider order without counts`() {
        val suggestions = listOf(
            FacetedTagSuggestion("unknown first", SearchFacet.TAG, count = null),
            FacetedTagSuggestion("small", SearchFacet.TAG, count = 2),
            FacetedTagSuggestion("popular", SearchFacet.TAG, count = 100),
            FacetedTagSuggestion("unknown second", SearchFacet.TAG, count = null),
        )

        assertEquals(
            listOf("popular", "small", "unknown first", "unknown second"),
            rankFacetedTagSuggestions(suggestions, "", 10).map(FacetedTagSuggestion::text),
        )
    }

    private fun suggestion(
        text: String,
        count: Int? = null,
        alternateText: String? = null,
    ) = TagSuggestion(text = text, type = "tag", count = count, alternateText = alternateText)
}
