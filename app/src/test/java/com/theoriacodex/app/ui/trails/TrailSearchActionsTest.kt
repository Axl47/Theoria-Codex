package com.theoriacodex.app.ui.trails

import com.theoriacodex.app.search.searchExecutionKey
import com.theoriacodex.app.search.state.SearchSourceScope
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.SavedSearchEntry
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrailSearchActionsTest {
    private val danbooru = Query(QueryMode.Source(SourceKey.DANBOORU), listOf("aurora"), emptyList(), SortMode.POPULAR, null, null)
    private val unified = danbooru.copy(mode = QueryMode.Unified)
    private val opened = mutableListOf<RecentSearchEntry>()
    private val toasts = mutableListOf<String>()

    private fun open(query: Query, available: Set<SourceKey>) = openTrailSearch(query, available, { opened += it }, { toasts += it })

    @Test
    fun `an available source opens its search`() {
        open(danbooru, setOf(SourceKey.DANBOORU))

        assertEquals(listOf(danbooru), opened.map { it.query })
        assertEquals(emptyList<String>(), toasts)
    }

    @Test
    fun `an unavailable source toasts and does not open`() {
        open(danbooru, setOf(SourceKey.PIXIV))

        assertEquals(emptyList<RecentSearchEntry>(), opened)
        assertEquals(listOf("Danbooru source is unavailable"), toasts)
    }

    @Test
    fun `a unified query opens without any source being available`() {
        open(unified, emptySet())

        assertEquals(listOf(unified), opened.map { it.query })
        assertEquals(emptyList<String>(), toasts)
    }

    @Test
    fun `a saved search the Search tab recorded for the same unified query counts as saved`() {
        val recorded = trailSearchEntry(unified).copy(sources = listOf(SourceKey.DANBOORU, SourceKey.PIXIV))
        val saved = listOf(SavedSearchEntry("id", "aurora", recorded, 0L))

        assertTrue(saved.isTrailSearchSaved(unified))
        assertFalse(saved.isTrailSearchSaved(Query(QueryMode.Unified, listOf("aurora", "snow"), emptyList(), SortMode.POPULAR, null, null)))
        assertFalse(emptyList<SavedSearchEntry>().isTrailSearchSaved(unified))
    }

    @Test
    fun `the shared entry keys a query by its own scope`() {
        val entry = trailSearchEntry(danbooru)

        assertEquals(danbooru, entry.query)
        assertEquals(searchExecutionKey(danbooru, SearchSourceScope.fromQuery(danbooru)), entry.queryHash)
    }
}
