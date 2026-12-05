package com.theoriacodex.app.search

import com.theoriacodex.app.search.omnibox.OmniboxKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchOmniboxKindTest {
    @Test
    fun `Search by image reads as its own title, not as a setting`() {
        assertNull(omniboxKindIcon(OmniboxKind.IMAGE_SEARCH).second)
        assertEquals("Setting", omniboxKindIcon(OmniboxKind.COMMAND).second)
    }
}
