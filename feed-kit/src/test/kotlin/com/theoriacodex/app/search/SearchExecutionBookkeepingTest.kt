package com.theoriacodex.app.search

import com.theoriacodex.app.search.state.SearchSourceScope
import com.theoriacodex.data.repository.InMemoryRecentsRepository
import com.theoriacodex.data.repository.DEFAULT_MAIN_PROFILE_ID
import com.theoriacodex.data.repository.InMemoryStatisticsRepository
import com.theoriacodex.domain.adapter.Page
import com.theoriacodex.domain.adapter.SourceAdapter
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.theoriacodex.domain.testing.FakeRegistry

class SearchExecutionBookkeepingTest {
    @Test fun `history retains failed attempts but statistics count partial and successful empty executions only`() = runTest {
        val pixiv = TestAdapter(SourceKey.PIXIV)
        val gelbooru = TestAdapter(SourceKey.GELBOORU)
        val recents = InMemoryRecentsRepository()
        val statistics = InMemoryStatisticsRepository()
        val empty = object : SourceAdapter by pixiv {
            override suspend fun search(query: Query, pageToken: String?): Page<Post> =
                pixiv.search(query, pageToken).copy(items = emptyList())
        }
        val owner = testSearchCoordinator(FakeRegistry(listOf(empty, gelbooru)),
            recentsRepository = recents, statisticsRepository = statistics)
        owner.initializeRoute()
        pixiv.failure = IllegalStateException("offline")
        val sourceFailed = owner.executeInitial(query(SourceKey.PIXIV, "source-failed"), SearchSourceScope.Single(SourceKey.PIXIV))
        assertFalse(sourceFailed.completedSuccessfully)
        owner.recordAcceptedSearch(sourceFailed)
        gelbooru.failure = IllegalStateException("offline")
        val allFailed = owner.executeInitial(unifiedQuery("all-failed"), SearchSourceScope.GlobalUnified)
        assertTrue(allFailed is SearchExecutionResult.Failure)
        owner.recordAcceptedSearch(allFailed)
        pixiv.failure = null
        val partial = owner.executeInitial(unifiedQuery("partial"), SearchSourceScope.GlobalUnified)
        assertTrue(partial.completedSuccessfully)
        owner.recordAcceptedSearch(partial)
        val successEmpty = owner.executeInitial(query(SourceKey.PIXIV, "empty"), SearchSourceScope.Single(SourceKey.PIXIV))
        assertTrue(successEmpty.completedSuccessfully)
        owner.recordAcceptedSearch(successEmpty)
        assertEquals(4, recents.observeSearches().first().size)
        val counters = statistics.observeLifetime(DEFAULT_MAIN_PROFILE_ID).first()
        assertEquals(2L, counters.activity.searchCount)
        assertEquals(2L, counters.searchesBySource[SourceKey.PIXIV])
        assertEquals(1L, counters.searchesBySource[SourceKey.GELBOORU])
    }
}
