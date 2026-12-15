package com.theoriacodex.app.ui

import com.theoriacodex.app.ui.trails.trailSearchEntry
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.RecentSearchKind
import com.theoriacodex.data.repository.SavedSearchEntry
import com.theoriacodex.data.repository.replaying
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Test

class SavedSearchOpensTest {
    private val aurora = Query(QueryMode.Unified, listOf("aurora"), emptyList(), SortMode.NEWEST, null, null)

    @Test
    fun `a query from the trail's Open in Search or from Play that replays as a saved search opens that saved search (ADR 0250)`() {
        val recorded = trailSearchEntry(aurora).copy(queryHash = "stored", sources = listOf(SourceKey.PIXIV, SourceKey.DANBOORU))
        val multi = RecentSearchEntry(aurora, "multi", 0L, RecentSearchKind.MULTI_SEARCH, listOf(SourceKey.DANBOORU, SourceKey.PIXIV))
        val pin = SavedSearchEntry("pin", "Aurora", recorded, 0L)
        val twin = SavedSearchEntry("twin", "Aurora again", recorded.copy(queryHash = "rehashed"), 1L)
        val multiPin = SavedSearchEntry("multi", "Aurora on two", multi.copy(queryHash = "older", sources = multi.sources.reversed()), 2L)
        val pins = listOf(pin, twin, multiPin)

        assertEquals(listOf(pin, twin), pins.replaying(trailSearchEntry(aurora)))
        assertEquals(listOf(pin, twin), pins.replaying(twin.search))
        assertEquals(listOf(multiPin), pins.replaying(multi))
        assertEquals(emptyList<SavedSearchEntry>(), pins.replaying(trailSearchEntry(aurora.copy(mode = QueryMode.Source(SourceKey.PIXIV)))))
    }
}
