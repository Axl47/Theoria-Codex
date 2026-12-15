package com.theoriacodex.domain.tags

import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class TagIdentityTest {
    @Test
    fun `spellings that differ in case, underscores or spacing share one identity on every dialect (ADR 0279)`() {
        val spellings = listOf("Wolf Tail", "wolf_tail", "  WOLF   tail ", "Wolf_Tail")

        listOf(SourceKey.GELBOORU, SourceKey.PIXIV).forEach { source ->
            listOf(::matchIdentity, ::sourceIdentity).forEach { identity ->
                assertEquals(1, spellings.map { identity(source, SearchTerm(it)) }.distinct().size)
            }
        }
    }

    @Test
    fun `an artist and a general tag with the same text are different tags (ADR 0279)`() {
        val artist = SearchTerm("mika", SearchFacet.ARTIST, "artist")

        assertNotEquals(matchIdentity(SourceKey.HITOMI, SearchTerm("mika")), matchIdentity(SourceKey.HITOMI, artist))
        assertNotEquals(sourceIdentity(SourceKey.HITOMI, SearchTerm("mika")), sourceIdentity(SourceKey.HITOMI, artist))
    }

    @Test
    fun `the general namespace on the tag facet is the same type as no namespace (ADR 0279)`() {
        val general = matchIdentity(SourceKey.HITOMI, SearchTerm("mika"))

        assertEquals(general, matchIdentity(SourceKey.HITOMI, SearchTerm("mika", sourceNamespace = "tag")))
        assertEquals(general, matchIdentity(SourceKey.HITOMI, SearchTerm("mika", sourceNamespace = "TAG")))
    }

    @Test
    fun `on underscore sources the source key decodes HTML entities and the match token does not (ADR 0279)`() {
        val encoded = SearchTerm("tom_&amp;_jerry")
        val decoded = SearchTerm("tom_&_jerry")

        assertEquals(sourceIdentity(SourceKey.GELBOORU, decoded), sourceIdentity(SourceKey.GELBOORU, encoded))
        assertNotEquals(matchIdentity(SourceKey.GELBOORU, decoded), matchIdentity(SourceKey.GELBOORU, encoded))
    }
}
