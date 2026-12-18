package com.theoriacodex.app.search

import androidx.compose.runtime.mutableStateOf
import com.theoriacodex.app.media.AnimatedDurationRange
import com.theoriacodex.app.media.DurationFilterMetadata
import com.theoriacodex.app.related.RelatedFeedProjection
import com.theoriacodex.app.search.state.SearchAction
import com.theoriacodex.app.search.state.SearchQueryUiState
import com.theoriacodex.app.search.state.SearchUiState
import com.theoriacodex.app.search.state.emptySearchQuery
import com.theoriacodex.app.ui.components.FeedView
import com.theoriacodex.app.ui.components.RelatedFeedPresentation
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.domain.model.DateRange
import com.theoriacodex.domain.model.MediaFilter
import com.theoriacodex.domain.model.NhentaiLanguageFilter
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchFilterModelTest {
    private val nhentai = QueryMode.Source(SourceKey.NHENTAI)
    private val filtered = emptySearchQuery(nhentai)
        .copy(sort = SortMode.TOP, media = MediaFilter.ANIMATED, dateRange = DateRange.LastDays(7))
        .withIncludeTermsAsRequired(
            listOf(SearchTerm("full color", SearchFacet.TAG, "tag"), SearchTerm("english", SearchFacet.LANGUAGE, "language")),
        )
    private val filteredServer =
        SearchServerFilters(SortMode.TOP, MediaFilter.ANIMATED, DateRange.LastDays(7), fullColor = true, NhentaiLanguageFilter.ENGLISH)
    private val unfilteredServer = SearchQueryUiState().serverFilters()
    private val hidingAll = FeedFabRestoreState(hideLiked = true, hideSaved = true, hideWatched = true)
    private val unfilteredFeed = feed()

    private fun feed(animated: Boolean = false, range: AnimatedDurationRange = AnimatedDurationRange.Full) = SearchFeed(
        animatedFilterActive = animated,
        animatedDurationRange = range,
        isNhentaiSourceMode = false,
        displayResults = emptyList(),
        view = FeedView(
            filters = SearchVisibilityFilters(),
            durations = DurationFilterMetadata(emptyMap(), emptyMap()),
            durationFilterActive = !range.isFullRange,
            visiblePosts = emptyList(),
            related = RelatedFeedPresentation(emptyList(), emptyMap(), RelatedFeedProjection(emptyList())),
            postFilter = { posts, _ -> posts },
        ),
    )

    @Test fun `server filters follow the draft, nhentai terms included`() {
        assertEquals(filteredServer, SearchQueryUiState(draft = filtered).serverFilters())
        assertEquals(
            SearchServerFilters(SortMode.NEWEST, MediaFilter.ANY, null, fullColor = false, NhentaiLanguageFilter.ANY),
            SearchQueryUiState(applied = filtered).serverFilters(),
        )
    }

    @Test fun `the filter button names each active filter and nothing when none is on`() {
        assertEquals(
            listOf("Top", "7 days", "Animated", "10s - 1m", "Full color", "English", "Hide liked", "Hide saved", "Hide watched"),
            searchFilterLabels(filteredServer, feed(animated = true, AnimatedDurationRange(2, 12)), hidingAll),
        )
        assertEquals(emptyList<String>(), searchFilterLabels(unfilteredServer, unfilteredFeed, FeedFabRestoreState()))
    }

    @Test fun `the filter count takes sort and date from the search on screen, not the draft`() {
        val feed = feed(animated = true, AnimatedDurationRange(2, 12))
        fun count(query: SearchQueryUiState) = activeSearchFilterCount(SearchUiState(query = query), feed, hidingAll)

        assertEquals(9, count(SearchQueryUiState(draft = filtered, applied = filtered)))
        assertEquals(7, count(SearchQueryUiState(draft = filtered)))
        assertEquals(0, activeSearchFilterCount(SearchUiState(), unfilteredFeed, FeedFabRestoreState()))
    }

    @Test fun `clearing filters resets every one and its undo puts them back`() {
        val current = mutableStateOf(filteredServer)
        val sent = mutableListOf<SearchAction>()
        val fabs = mutableListOf<FeedFabRestoreState>()
        val before = hidingAll.withSearchAnimationFilter(nhentai) { it.copy(durationMinBucket = 2, durationMaxBucket = 12) }
        val state = SearchUiState(query = SearchQueryUiState(draft = filtered, applied = filtered))
        val undo = SearchFilterActions(state, before, current, sent::add, fabs::add).clearFilters(filteredServer)

        assertEquals(
            listOf(
                SearchAction.SelectSort(SortMode.NEWEST), SearchAction.SetMedia(MediaFilter.ANY), SearchAction.SetDateRange(null),
                SearchAction.SetNhentaiFullColor(false), SearchAction.SetNhentaiLanguage(NhentaiLanguageFilter.ANY),
                SearchAction.SettleSearch,
            ),
            sent,
        )
        assertEquals(listOf(FeedFabRestoreState().withSearchAnimationFilter(nhentai) { it }), fabs)

        sent.clear()
        current.value = unfilteredServer
        undo()
        assertEquals(
            listOf(
                SearchAction.SelectSort(SortMode.TOP), SearchAction.SetMedia(MediaFilter.ANIMATED),
                SearchAction.SetDateRange(DateRange.LastDays(7)), SearchAction.SetNhentaiFullColor(true),
                SearchAction.SetNhentaiLanguage(NhentaiLanguageFilter.ENGLISH), SearchAction.SettleSearch,
            ),
            sent,
        )
        assertEquals(before, fabs.last())
    }

    @Test fun `a reset leaves nhentai terms alone when neither of their filters is on`() {
        val sent = mutableListOf<SearchAction>()
        SearchFilterActions(SearchUiState(), FeedFabRestoreState(), mutableStateOf(unfilteredServer), sent::add, {}).resetFilterDraft()

        assertEquals(
            listOf(SearchAction.SelectSort(SortMode.NEWEST), SearchAction.SetMedia(MediaFilter.ANY), SearchAction.SetDateRange(null)),
            sent,
        )
    }
}
