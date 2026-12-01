package com.theoriacodex.app.codex

import com.theoriacodex.app.search.state.emptySearchQuery
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SearchTerm
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchSaveMemoryTest {
    private val search = query("blue_sky")
    private val other = query("red_sky")

    private fun query(tag: String): Query = emptySearchQuery().withIncludeTermsAsRequired(listOf(SearchTerm(tag)))

    @Test fun `codices saved to from the same search outrank tag relevance, most used first (ADR 0078)`() {
        val memory = SearchSaveMemory()
        memory.record(search, "a")
        memory.record(search, "b")
        memory.record(search, "b")
        val boosted = memory.boost(search, mapOf("c" to 0.95, "a" to 0.9))
        assertEquals(listOf("b", "a", "c"), boosted.entries.sortedByDescending { it.value }.map { it.key })
    }

    @Test fun `watching a search reports its saves as they are recorded, and no other search's (ADR 0146)`() = runTest {
        val memory = SearchSaveMemory()
        val seen = mutableListOf<Map<String, Int>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { memory.observeSaves(search).collect { seen += it } }

        memory.record(other, "b")
        memory.record(search, "a")
        memory.record(search, "a")

        assertEquals(listOf(emptyMap<String, Int>(), mapOf("a" to 1), mapOf("a" to 2)), seen)
        assertEquals(emptyMap<String, Int>(), memory.observeSaves(null).first())
    }

    @Test fun `other searches and saves without a search are unaffected (ADR 0078)`() {
        val memory = SearchSaveMemory()
        memory.record(search, "a")
        memory.record(null, "b")
        val relevance = mapOf("c" to 0.5)
        assertEquals(relevance, memory.boost(other, relevance))
        assertEquals(relevance, memory.boost(null, relevance))
        assertTrue(memory.boost(search, relevance).getValue("a") > 1.0)
    }
}
