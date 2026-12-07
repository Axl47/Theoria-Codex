package com.theoriacodex.app.vision

import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.vision.PredictedTag
import com.theoriacodex.domain.vision.PredictedTagIndex
import org.junit.Assert.assertEquals
import org.junit.Test

class DescriptionRankingTest {
    private fun id(n: Int) = PostId(SourceKey.DANBOORU, "p$n")

    private val tags = PredictedTagIndex(
        byPost = mapOf(
            id(1) to listOf(PredictedTag("umbrella", 0.9f, PredictedTag.Kind.GENERAL), PredictedTag("rain", 0.5f, PredictedTag.Kind.GENERAL)),
            id(2) to listOf(PredictedTag("holding_umbrella", 0.8f, PredictedTag.Kind.GENERAL)),
            id(3) to listOf(PredictedTag("1girl", 0.99f, PredictedTag.Kind.GENERAL)),
        ),
        baseRates = mapOf("umbrella" to 0.01, "holding umbrella" to 0.005, "rain" to 0.02, "1girl" to 0.4),
    )

    @Test
    fun `the tag term averages every matching vocabulary tag, so a post holding only some of them scores less`() {
        assertEquals(mapOf(id(1) to (0.9f + 0.5f) / 2), DescriptionRanking.tagTerm("umbrellas in the rain", tags))
        assertEquals(mapOf(id(1) to 0.9f / 2, id(2) to 0.8f / 2), DescriptionRanking.tagTerm("holding an umbrella", tags))
        assertEquals(emptyMap<PostId, Float>(), DescriptionRanking.tagTerm("a quiet harbour", tags))
    }

    @Test
    fun `posts below the floor never show, a matching tag outranks a closer picture, and equal pictures score only by tags (ADR 0261)`() {
        val cosines = mapOf(id(1) to 0.24f, id(2) to 0.30f, id(3) to 0.26f, id(4) to 0.19f)
        val ranked = DescriptionRanking.scores(cosines, mapOf(id(1) to 0.7f, id(4) to 1f))

        assertEquals(listOf(id(1), id(2), id(3)), ranked.entries.sortedByDescending { it.value }.map { it.key })

        val identical = DescriptionRanking.scores(mapOf(id(1) to 0.25f, id(2) to 0.25f), mapOf(id(2) to 0.5f))
        assertEquals(mapOf(id(1) to 0f, id(2) to 1.5f), identical)
    }

    @Test
    fun `at most two percent of the searched posts show, between 50 and 300`() {
        assertEquals(listOf(50, 50, 200, 300), listOf(0, 1_000, 10_000, 100_000).map(DescriptionRanking::shown))
    }
}
