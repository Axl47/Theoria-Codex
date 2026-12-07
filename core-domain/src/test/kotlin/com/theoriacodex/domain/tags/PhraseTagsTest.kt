package com.theoriacodex.domain.tags

import org.junit.Assert.assertEquals
import org.junit.Test

class PhraseTagsTest {
    @Test
    fun `a tag matches when every word of it is in the phrase, ignoring stop words, case, underscores and plurals`() {
        val phrase = PhraseTags("Umbrellas in the Rain")
        val tags = listOf("umbrella", "rain", "holding_umbrella", "in", "rainbow", "the", "1girl")

        assertEquals(listOf("umbrella", "rain"), tags.filter(phrase::matches))
        assertEquals(listOf("holding_umbrella"), tags.filter(PhraseTags("girl holding an umbrella")::matches) - "umbrella")
        assertEquals(emptyList<String>(), tags.filter(PhraseTags("of the in")::matches))
    }
}
