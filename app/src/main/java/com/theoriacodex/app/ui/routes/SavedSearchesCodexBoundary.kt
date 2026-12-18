package com.theoriacodex.app.ui.routes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.theoriacodex.app.media.MediaDurationStates
import com.theoriacodex.app.codex.SAVED_SEARCHES_CODEX_ID
import com.theoriacodex.app.codex.SavedSearchesCodexViewModel
import com.theoriacodex.app.di.DataDependencies
import com.theoriacodex.app.di.FeatureDependencies
import com.theoriacodex.app.di.SourceDependencies
import com.theoriacodex.app.codex.savedNewPosts
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.domain.model.Codex

@Composable
internal fun SavedSearchesCodexBoundary(
    data: DataDependencies,
    sources: SourceDependencies,
    features: FeatureDependencies,
    settings: com.theoriacodex.data.repository.AppSettings,
    filters: FeedFabRestoreState,
    sort: CodexSortMode,
    durationStates: MediaDurationStates,
    followNewMarks: Boolean,
    content: @Composable (CodexDetailDestinationState) -> Unit,
) {
    val entries = rememberRetained("saved-searches") { data.savedSearches.observeSavedSearches() }.value ?: return
    val news = rememberRetained("saved-search-new-posts") { data.uiRestoreRepository.observeSavedSearchNewPosts() }.value ?: return
    val available = sources.availableSources.collectAsStateWithLifecycle().value
    val owner = viewModel<SavedSearchesCodexViewModel>(
        viewModelStoreOwner = com.theoriacodex.app.codex.LocalSavedCodexSessionOwner.current
            ?: checkNotNull(androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner.current),
        factory = SavedSearchesCodexViewModel.factory(features.search, data.cacheRepository, features.relatedPosts),
    )
    val selected = remember(entries, filters.excludedSavedSearches) {
        val excluded = filters.excludedSavedSearches.toSet()
        entries.filterNot { it.id in excluded }
    }
    val live = rememberLiveCollectionPosts(
        data, SAVED_SEARCHES_CODEX_ID, settings.activeProfileId, owner, selected.mapNotNull { news.marks[it.id] },
        sort, durationStates, followNewMarks,
        newOnOpen = { savedNewPosts(emptyList(), entries.mapNotNull { news.marks[it.id] })[SAVED_SEARCHES_CODEX_ID].orEmpty() },
        feedInputs = listOf(selected, settings.runtime, available),
    ) { usage, durations -> owner.synchronize(selected, settings, available, sort, usage, durations) }
    content(CodexDetailDestinationState(
        codex = Codex(SAVED_SEARCHES_CODEX_ID, "Searches", 0), items = emptyList(), posts = live.posts,
        activeProfile = settings.activeRecommendationProfile(), availableSources = available,
        resolveUnknownAnimatedDurations = settings.contentFilters.resolveUnknownAnimatedDurations,
        savedSearchOwner = owner, savedSearches = entries, loading = live.loading, newPostIds = live.newPostIds,
    ))
}
