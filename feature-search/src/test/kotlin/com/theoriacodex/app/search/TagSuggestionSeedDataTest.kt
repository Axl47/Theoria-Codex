package com.theoriacodex.app.search

import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Test

class TagSuggestionSeedDataTest {
    @Test
    fun `a malformed seed entry skips only itself`() {
        val seeds = parseSeedTagSuggestions(
            """{"sources":{"PIXIV":[{"text":"before"},{"text":["not","text"]},{"text":"after","count":3}]}}""",
        )

        assertEquals(listOf("before", "after"), seeds.getValue(SourceKey.PIXIV).map { it.text })
    }
}
