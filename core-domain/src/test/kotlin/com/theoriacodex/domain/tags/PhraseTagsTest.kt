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

    @Test
    fun `stop words inside a tag are ignored on both sides, but a tag of only stop words never matches`() {
        val phrase = PhraseTags("a girl looking at the viewer, hair over one eye")

        assertEquals(true, phrase.matches("looking_at_viewer"))
        assertEquals(true, phrase.matches("hair_over_one_eye"))
        assertEquals(false, phrase.matches("looking_away"))
        assertEquals(false, phrase.matches("at_the"))
    }

    @Test
    fun `plurals trim one ending only, so glass and dress keep their s and es plurals fold`() {
        assertEquals(true, PhraseTags("red dresses").matches("dress"))
        assertEquals(true, PhraseTags("two horses").matches("horse"))
        assertEquals(true, PhraseTags("a glass").matches("glasses"))
        assertEquals(true, PhraseTags("glasses").matches("glass"))
        assertEquals(true, PhraseTags("boxes and watches").matches("box"))
        assertEquals(false, PhraseTags("glass").matches("gla"))
        assertEquals(false, PhraseTags("dress").matches("dre"))
    }
}
