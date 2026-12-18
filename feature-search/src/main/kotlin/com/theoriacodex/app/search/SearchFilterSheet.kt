package com.theoriacodex.app.search

import androidx.compose.runtime.Composable
import com.theoriacodex.app.media.AnimatedDurationRange
import com.theoriacodex.app.search.state.SearchAction
import com.theoriacodex.app.search.state.SearchUiState
import com.theoriacodex.app.ui.components.FeedFilterSheet
import com.theoriacodex.app.ui.components.FilterChoiceChip
import com.theoriacodex.app.ui.components.FilterSection
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.domain.model.MediaFilter
import com.theoriacodex.domain.model.NhentaiLanguageFilter
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SortMode

@Composable
internal fun SearchFilterSheet(
    state: SearchUiState,
    feed: SearchFeed,
    fabRestoreState: FeedFabRestoreState,
    onAction: (SearchAction) -> Unit,
    onFabRestoreStateChange: (FeedFabRestoreState) -> Unit,
    onReset: () -> Unit,
    onTriage: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val mode = state.query.draft.mode
    FilterSheet(
        query = state.query.draft,
        onAction = onAction,
        animatedOnly = state.query.draft.media == MediaFilter.ANIMATED,
        onAnimatedOnlyChange = { enabled ->
            onAction(SearchAction.SetMedia(if (enabled) MediaFilter.ANIMATED else MediaFilter.ANY))
        },
        animatedDurationRange = feed.animatedDurationRange,
        onAnimatedDurationRangeChange = { range ->
            onFabRestoreStateChange(
                fabRestoreState.withSearchAnimationFilter(mode) {
                    it.copy(durationMinBucket = range.normalizedMinBucket, durationMaxBucket = range.normalizedMaxBucket)
                },
            )
        },
        showAnimatedOnlyFilter = !feed.isNhentaiSourceMode,
        hideLiked = fabRestoreState.hideLiked,
        onHideLikedChange = { enabled -> onFabRestoreStateChange(fabRestoreState.copy(hideLiked = enabled)) },
        hideSaved = fabRestoreState.hideSaved,
        onHideSavedChange = { enabled -> onFabRestoreStateChange(fabRestoreState.copy(hideSaved = enabled)) },
        hideWatched = fabRestoreState.hideWatched,
        onHideWatchedChange = { enabled -> onFabRestoreStateChange(fabRestoreState.copy(hideWatched = enabled)) },
        nhentaiFullColorFilter = state.query.nhentaiFullColorFilter,
        nhentaiLanguageFilter = state.query.nhentaiLanguageFilter,
        onReset = onReset,
        onTriage = onTriage,
        onDismiss = onDismiss,
    )
}

@Composable
private fun FilterSheet(
    query: Query,
    onAction: (SearchAction) -> Unit,
    animatedOnly: Boolean,
    onAnimatedOnlyChange: (Boolean) -> Unit,
    animatedDurationRange: AnimatedDurationRange,
    onAnimatedDurationRangeChange: (AnimatedDurationRange) -> Unit,
    showAnimatedOnlyFilter: Boolean,
    hideLiked: Boolean,
    onHideLikedChange: (Boolean) -> Unit,
    hideSaved: Boolean,
    onHideSavedChange: (Boolean) -> Unit,
    hideWatched: Boolean,
    onHideWatchedChange: (Boolean) -> Unit,
    nhentaiFullColorFilter: Boolean,
    nhentaiLanguageFilter: NhentaiLanguageFilter,
    onReset: () -> Unit,
    onTriage: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    FeedFilterSheet(onDismiss = onDismiss, onReset = onReset, onTriage = onTriage) {
        FilterSection("Sort") {
            SortMode.entries.forEach { mode ->
                FilterChoiceChip(sortModeLabel(mode), query.sort == mode) { onAction(SearchAction.SelectSort(mode)) }
            }
        }
        FilterSection("Show") {
            if (showAnimatedOnlyFilter) {
                FilterChoiceChip("Animated only", animatedOnly) { onAnimatedOnlyChange(!animatedOnly) }
            } else {
                FilterChoiceChip("Full color", nhentaiFullColorFilter) {
                    onAction(SearchAction.SetNhentaiFullColor(!nhentaiFullColorFilter))
                }
            }
            FilterChoiceChip("Hide liked", hideLiked) { onHideLikedChange(!hideLiked) }
            FilterChoiceChip("Hide saved", hideSaved) { onHideSavedChange(!hideSaved) }
            FilterChoiceChip("Hide watched", hideWatched) { onHideWatchedChange(!hideWatched) }
        }
        if (showAnimatedOnlyFilter) {
            AnimatedDurationRangeControl(range = animatedDurationRange, onRangeChange = onAnimatedDurationRangeChange)
        } else {
            FilterSection("Language") {
                NhentaiLanguageFilter.entries.forEach { filter ->
                    FilterChoiceChip(nhentaiLanguageLabel(filter), nhentaiLanguageFilter == filter) {
                        onAction(SearchAction.SetNhentaiLanguage(filter))
                    }
                }
            }
        }
        DateRangeFilterSection(
            range = query.dateRange,
            onRangeChange = { range -> onAction(SearchAction.SetDateRange(range)) },
        )
    }
}

internal fun nhentaiLanguageLabel(filter: NhentaiLanguageFilter): String = when (filter) {
    NhentaiLanguageFilter.ANY -> "Any"
    NhentaiLanguageFilter.ENGLISH -> "English"
    NhentaiLanguageFilter.CHINESE -> "Chinese"
    NhentaiLanguageFilter.JAPANESE -> "Japanese"
}
