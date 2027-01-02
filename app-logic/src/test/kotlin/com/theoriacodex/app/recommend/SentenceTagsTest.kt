package com.theoriacodex.app.recommend

import org.junit.Assert.assertEquals
import org.junit.Test

class SentenceTagsTest {
    private fun tags(sentence: String, counts: Map<String, Int>) = sentenceTags(sentenceRuns(sentence), counts)
    private fun searches(sentence: String, counts: Map<String, Int>) = sentenceSearches(tags(sentence, counts), counts)

    @Test fun `a sentence is searched by its rarest words in pairs, then by the rarest alone`() {
        val counts = mapOf("calm" to 0, "city" to 40_000, "rain" to 51_000, "rainy" to 300, "night" to 181_000)

        assertEquals(
            listOf(listOf("city", "rain"), listOf("city", "night"), listOf("rain", "night"), listOf("city")),
            searches("Calm rainy city at night", counts),
        )
    }

    @Test fun `a longer match replaces its parts and a word keeps one spelling`() {
        val counts = mapOf("ice_cream" to 9_000, "ice" to 20_000, "cream" to 5_000, "light" to 90_000, "lights" to 40, "friend" to 800, "friends" to 3_000)

        assertEquals(listOf("friends", "ice_cream", "light"), tags("two friends sharing ice cream, lights and light", counts))
    }

    @Test fun `weak words count only while fewer than two strong ones are known`() {
        val strong = mapOf("lonely" to 400, "train_station" to 3_000, "night" to 181_000)

        assertEquals(listOf(listOf("train_station", "night"), listOf("train_station")), searches("lonely train station at night", strong))
        assertEquals(listOf(listOf("lonely", "night"), listOf("lonely")), searches("lonely night", strong))
    }

    @Test fun `a vague word counts only inside a longer match`() {
        assertEquals(listOf("full_moon"), tags("the full moon", mapOf("full" to 900, "moon" to 60_000, "full_moon" to 20_000)))
    }

    @Test fun `filler, unknown words and near-empty tags find nothing`() {
        assertEquals(emptyList<List<String>>(), searches("melancholy with the people", mapOf("melancholy" to 19, "people" to 9_000, "with" to 50)))
    }
}
