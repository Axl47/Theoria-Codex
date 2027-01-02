package com.theoriacodex.app.search

import com.theoriacodex.app.search.state.SearchSourceScope
import com.theoriacodex.data.repository.DEFAULT_MAIN_PROFILE_ID
import com.theoriacodex.data.repository.InMemorySettingsRepository
import com.theoriacodex.data.repository.InMemoryStatisticsRepository
import com.theoriacodex.domain.adapter.FacetedSearchScope
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import com.theoriacodex.domain.testing.FakeRegistry

class SearchedTermHistoryTest {
    @Test
    fun `typed searched terms are counted and suggested only in their own scope`() = runTest {
        val artistScope = FacetedSearchScope(SearchFacet.ARTIST, "artist")
        val adapter = FacetedAdapter(SourceKey.HITOMI, linkedSetOf(FacetedSearchScope.All, artistScope), emptyList(), emptyList())
        val statistics = InMemoryStatisticsRepository()
        val coordinator = testSearchCoordinator(FakeRegistry(listOf(adapter, TestAdapter(SourceKey.PIXIV))), statisticsRepository = statistics)
        coordinator.initializeRoute()
        val artist = SearchTerm("najar", SearchFacet.ARTIST, "artist")
        val hitomi = SearchSourceScope.Single(SourceKey.HITOMI)
        val query = query(SourceKey.HITOMI, "nature").let { it.withIncludeTermsAsRequired(it.includeTerms + artist) }

        coordinator.recordAcceptedSearch(coordinator.executeInitial(query, hitomi) as SearchExecutionResult.Success)

        assertEquals(setOf(SearchTerm("nature"), artist), statistics.observeLifetime(DEFAULT_MAIN_PROFILE_ID).first().searchesByTag.keys.mapTo(mutableSetOf()) { it.term })
        suspend fun searched(query: Query, sourceScope: SearchSourceScope, scope: FacetedSearchScope) =
            coordinator.fetchAutocomplete(query, sourceScope, scope, "na").searchedTags
        withContext(Dispatchers.Default) {
            withTimeout(5_000) { while (searched(query, hitomi, FacetedSearchScope.All).size < 2) delay(10) }
        }
        assertEquals(listOf(artist), searched(query, hitomi, artistScope))
        assertEquals(
            listOf(SearchTerm("nature")),
            searched(query.copy(mode = QueryMode.Unified), SearchSourceScope.Temporary(listOf(SourceKey.HITOMI, SourceKey.PIXIV)), FacetedSearchScope.All),
        )
    }

    @Test
    fun `search started on Main and accepted after switching to Alt is credited to Main`() = runTest {
        val settings = InMemorySettingsRepository()
        val alt = settings.addRecommendationProfile("Alt").profileId
        settings.setActiveProfile(DEFAULT_MAIN_PROFILE_ID)
        val statistics = InMemoryStatisticsRepository()
        val coordinator = testSearchCoordinator(FakeRegistry(listOf(TestAdapter(SourceKey.PIXIV))),
            settingsRepository = settings, statisticsRepository = statistics)
        coordinator.initializeRoute()
        val pixiv = SearchSourceScope.Single(SourceKey.PIXIV)

        val result = coordinator.executeInitial(query(SourceKey.PIXIV, "nature"), pixiv)
        settings.setActiveProfile(alt)
        coordinator.recordAcceptedSearch(result)

        assertEquals(1L, statistics.observeLifetime(DEFAULT_MAIN_PROFILE_ID).first().activity.searchCount)
        assertEquals(0L, statistics.observeLifetime(alt).first().activity.searchCount)
    }

    @Test
    fun `searched-term suggestions follow the active profile`() = runTest {
        val settings = InMemorySettingsRepository()
        val alt = settings.addRecommendationProfile("Alt").profileId
        settings.setActiveProfile(DEFAULT_MAIN_PROFILE_ID)
        val coordinator = testSearchCoordinator(FakeRegistry(listOf(TestAdapter(SourceKey.PIXIV))),
            settingsRepository = settings, statisticsRepository = InMemoryStatisticsRepository())
        coordinator.initializeRoute()
        val pixiv = SearchSourceScope.Single(SourceKey.PIXIV)
        suspend fun accept(term: String) =
            coordinator.recordAcceptedSearch(coordinator.executeInitial(query(SourceKey.PIXIV, term), pixiv))
        suspend fun awaitSearched(expected: String) = withContext(Dispatchers.Default) {
            withTimeout(5_000) {
                while (coordinator.fetchAutocomplete(query(SourceKey.PIXIV, "x"), pixiv, FacetedSearchScope.All, "na")
                        .searchedTags.map { it.value } != listOf(expected)) delay(10)
            }
        }

        accept("nature")
        settings.setActiveProfile(alt)
        accept("navy")

        awaitSearched("navy")
        settings.setActiveProfile(DEFAULT_MAIN_PROFILE_ID)
        awaitSearched("nature")
    }
}
