package com.theoriacodex.data.android

import com.theoriacodex.domain.tags.decodeHtmlEntities
import com.theoriacodex.domain.tags.normalizeGelbooruToken
import com.theoriacodex.domain.tags.normalizeMatchToken
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class TagWhitespaceRuntimeTest {
    private val whitespace = Regex("\\s+")

    @Test
    fun skippingTheWhitespaceRegexNeverChangesHowThisRuntimeSpellsATag_adr_0010() {
        for (code in Char.MIN_VALUE.code..Char.MAX_VALUE.code) {
            val character = code.toChar()
            assertSpelledAsBefore("a${character}b")
            assertSpelledAsBefore("a ${character}b")
            assertSpelledAsBefore("a$character b")
        }
        val pieces = listOf(
            "a", "B", "İ", "Σ", "ラム", "(", "_", " ", "  ", "\t", "\n", "\u001C", "\u0085", "\u00A0", "\u2003",
            "\u2028", "\u3000", "\uD83D\uDE00", "\uD800", "&amp;", "&#32;", "&#x3000;", "&", ";",
        )
        val random = Random(741)
        repeat(RANDOM_TAGS) {
            assertSpelledAsBefore(List(random.nextInt(MAX_PIECES)) { pieces.random(random) }.joinToString(""))
        }
    }

    private fun assertSpelledAsBefore(tag: String) {
        assertEquals(tag, tag.trim().lowercase().replace('_', ' ').replace(whitespace, " "), normalizeMatchToken(tag))
        assertEquals(tag, decodeHtmlEntities(tag).trim().lowercase().replace(whitespace, "_"), normalizeGelbooruToken(tag))
    }

    private companion object {
        const val RANDOM_TAGS = 50_000
        const val MAX_PIECES = 8
    }
}
