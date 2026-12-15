package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTagType
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SourceKey
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchedTagTotalsTest {
    private val artist = SearchTerm("wolf", SearchFacet.ARTIST, "artist")

    @Test
    fun `a searched tag is its type and match token, and a blank spelling is no tag (ADR 0279)`() {
        val totals = searchedTagTotals(
            mapOf(
                SearchedTagKey(SourceKey.GELBOORU, SearchTerm("Wolf_Tail")) to 1L,
                SearchedTagKey(SourceKey.GELBOORU, artist) to 1L,
                SearchedTagKey(SourceKey.GELBOORU, SearchTerm(" _ ")) to 9L,
            ),
        )

        assertEquals(
            setOf(SearchTagType.General to "wolf tail", artist.tagType to "wolf"),
            totals.map { it.type to it.token }.toSet(),
        )
    }

    @Test
    fun `spellings of one tag on a source add up without overflowing (ADR 0279)`() {
        val counts = mapOf(
            SearchedTagKey(SourceKey.GELBOORU, SearchTerm("wolf")) to 2L,
            SearchedTagKey(SourceKey.GELBOORU, SearchTerm("Wolf")) to 3L,
            SearchedTagKey(SourceKey.PIXIV, SearchTerm("fox")) to Long.MAX_VALUE,
            SearchedTagKey(SourceKey.PIXIV, SearchTerm("Fox")) to 1L,
        )

        assertEquals(mapOf("wolf" to 5L, "fox" to Long.MAX_VALUE), searchedTagTotals(counts).associate { it.token to it.count })
    }

    @Test
    fun `sources combine by the busiest one and an artist and a tag of one name stay apart (ADR 0279)`() {
        val counts = mapOf(
            SearchedTagKey(SourceKey.GELBOORU, SearchTerm("wolf")) to 1L,
            SearchedTagKey(SourceKey.GELBOORU, SearchTerm("Wolf")) to 1L,
            SearchedTagKey(SourceKey.DANBOORU, SearchTerm("wolf")) to 3L,
            SearchedTagKey(SourceKey.PIXIV, SearchTerm("wolf")) to 1L,
            SearchedTagKey(SourceKey.PIXIV, artist) to 4L,
        )

        assertEquals(
            mapOf(SearchTagType.General to 3L, artist.tagType to 4L),
            searchedTagTotals(counts).associate { it.type to it.count },
        )
    }

    @Test
    fun `the shown spelling is the most searched one, ties preferring lowercase in any order (ADR 0279)`() {
        val spellings = listOf(
            SearchedTagKey(SourceKey.GELBOORU, SearchTerm("Wolf")) to 2L,
            SearchedTagKey(SourceKey.DANBOORU, SearchTerm("wolf", sourceNamespace = "tag")) to 2L,
            SearchedTagKey(SourceKey.PIXIV, SearchTerm("wolf")) to 2L,
            SearchedTagKey(SourceKey.PIXIV, SearchTerm("WOLF")) to 1L,
        )

        listOf(spellings, spellings.reversed()).forEach { ordered ->
            assertEquals(SearchTerm("wolf"), searchedTagTotals(ordered.toMap()).single().term)
        }
        assertEquals(
            SearchTerm("WOLF"),
            searchedTagTotals((spellings + (SearchedTagKey(SourceKey.PIXIV, SearchTerm("WOLF")) to 3L)).toMap()).single().term,
        )
    }

    @Test
    fun `the last searched day is the latest of any spelling on any source (ADR 0279)`() {
        val gelbooru = SearchedTagKey(SourceKey.GELBOORU, SearchTerm("wolf"))
        val pixiv = SearchedTagKey(SourceKey.PIXIV, SearchTerm("Wolf"))
        val fox = SearchedTagKey(SourceKey.PIXIV, SearchTerm("fox"))
        val searchedOn = mapOf(gelbooru to LocalDate.of(2026, 1, 2), pixiv to LocalDate.of(2026, 3, 4))

        val totals = searchedTagTotals(listOf(gelbooru, pixiv, fox).associateWith { 1L }, searchedOn).associateBy { it.token }

        assertEquals(LocalDate.of(2026, 3, 4), totals.getValue("wolf").lastSearchedOn)
        assertNull(totals.getValue("fox").lastSearchedOn)
    }
}
