package com.theoriacodex.app.search

import androidx.compose.runtime.State
import com.theoriacodex.app.media.AnimatedDurationRange
import com.theoriacodex.app.media.animatedDurationRangeLabel
import com.theoriacodex.app.search.state.SearchAction
import com.theoriacodex.app.search.state.SearchQueryUiState
import com.theoriacodex.app.search.state.SearchUiState
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.domain.model.DateRange
import com.theoriacodex.domain.model.MediaFilter
import com.theoriacodex.domain.model.NhentaiLanguageFilter
import com.theoriacodex.domain.model.SortMode

internal class SearchFilterActions(
    private val state: SearchUiState,
    private val fabRestoreState: FeedFabRestoreState,
    private val currentServerFilters: State<SearchServerFilters>,
    private val onAction: (SearchAction) -> Unit,
    private val onFabRestoreStateChange: (FeedFabRestoreState) -> Unit,
) {
    private fun applyServerFilters(filters: SearchServerFilters) {
        onAction(SearchAction.SelectSort(filters.sort))
        onAction(SearchAction.SetMedia(filters.media))
        onAction(SearchAction.SetDateRange(filters.dateRange))
        if (filters.fullColor != currentServerFilters.value.fullColor) onAction(SearchAction.SetNhentaiFullColor(filters.fullColor))
        if (filters.language != currentServerFilters.value.language) onAction(SearchAction.SetNhentaiLanguage(filters.language))
    }

    fun resetFilterDraft() {
        applyServerFilters(DEFAULT_SERVER_FILTERS)
        onFabRestoreStateChange(
            fabRestoreState.copy(hideLiked = false, hideSaved = false, hideWatched = false)
                .withSearchAnimationFilter(state.query.draft.mode) { restoreState ->
                    restoreState.copy(
                        durationMinBucket = AnimatedDurationRange.Full.normalizedMinBucket,
                        durationMaxBucket = AnimatedDurationRange.Full.normalizedMaxBucket,
                    )
                },
        )
    }

    fun clearFilters(previousServerFilters: SearchServerFilters): () -> Unit {
        val previousFab = fabRestoreState
        resetFilterDraft()
        onAction(SearchAction.SettleSearch)
        return {
            onFabRestoreStateChange(previousFab)
            applyServerFilters(previousServerFilters)
            onAction(SearchAction.SettleSearch)
        }
    }
}

internal fun searchFilterLabels(
    serverFilters: SearchServerFilters,
    feed: SearchFeed,
    fabRestoreState: FeedFabRestoreState,
): List<String> = listOfNotNull(
    sortModeLabel(serverFilters.sort).takeIf { serverFilters.sort != SortMode.NEWEST },
    serverFilters.dateRange?.let(::dateRangeLabel),
    "Animated".takeIf { feed.animatedFilterActive },
    animatedDurationRangeLabel(feed.animatedDurationRange).takeIf { feed.animatedDurationFilterActive },
    "Full color".takeIf { serverFilters.fullColor },
    nhentaiLanguageLabel(serverFilters.language).takeIf { serverFilters.language != NhentaiLanguageFilter.ANY },
    "Hide liked".takeIf { fabRestoreState.hideLiked },
    "Hide saved".takeIf { fabRestoreState.hideSaved },
    "Hide watched".takeIf { fabRestoreState.hideWatched },
)

internal fun activeSearchFilterCount(state: SearchUiState, feed: SearchFeed, fabRestoreState: FeedFabRestoreState): Int =
    activeSearchFilterCount(
        appliedQuery = state.query.applied,
        animatedOnly = feed.animatedFilterActive,
        animatedDurationActive = feed.animatedDurationFilterActive,
        hideLiked = fabRestoreState.hideLiked,
        hideSaved = fabRestoreState.hideSaved,
        hideWatched = fabRestoreState.hideWatched,
        fullColor = state.query.nhentaiFullColorFilter,
        language = state.query.nhentaiLanguageFilter,
    )

internal data class SearchServerFilters(
    val sort: SortMode,
    val media: MediaFilter,
    val dateRange: DateRange?,
    val fullColor: Boolean,
    val language: NhentaiLanguageFilter,
)

internal fun SearchQueryUiState.serverFilters() =
    SearchServerFilters(draft.sort, draft.media, draft.dateRange, nhentaiFullColorFilter, nhentaiLanguageFilter)

private val DEFAULT_SERVER_FILTERS = SearchServerFilters(SortMode.NEWEST, MediaFilter.ANY, null, false, NhentaiLanguageFilter.ANY)
