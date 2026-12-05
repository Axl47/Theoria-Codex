package com.theoriacodex.app.ui.routes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.theoriacodex.app.codex.rememberCodexPostDurations
import com.theoriacodex.app.codex.rememberSortedCodexPosts
import com.theoriacodex.app.codex.rememberCodexPostUsage
import com.theoriacodex.app.codex.rememberNewPostsReload
import com.theoriacodex.app.media.MediaDurationStates
import com.theoriacodex.app.codex.SAVED_SEARCHES_CODEX_ID
import com.theoriacodex.app.codex.SavedSearchesCodexViewModel
import com.theoriacodex.app.di.DataDependencies
import com.theoriacodex.app.di.FeatureDependencies
import com.theoriacodex.app.di.SourceDependencies
import com.theoriacodex.app.codex.savedNewPosts
import com.theoriacodex.app.ui.rememberNewPostMarkers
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
    val usage = rememberCodexPostUsage(data.statisticsRepository, settings.activeProfileId, SAVED_SEARCHES_CODEX_ID, sort)
    val feed = owner.state.collectAsStateWithLifecycle().value
    val reloading = rememberNewPostsReload(owner, feed, selected.mapNotNull { news.marks[it.id] }, followNewMarks)
    val durations = rememberCodexPostDurations(feed.posts, sort, durationStates, SAVED_SEARCHES_CODEX_ID)
    LaunchedEffect(settings.activeProfileId, selected, settings.runtime, available, sort, usage, durations) {
        if (usage != null) owner.synchronize(selected, settings, available, sort, usage, durations)
    }
    val posts = rememberSortedCodexPosts(
        SAVED_SEARCHES_CODEX_ID, feed.posts, sort, usage, durations, settings.activeProfileId,
    ).orEmpty()
    val newPostIds = rememberNewPostMarkers(data, SAVED_SEARCHES_CODEX_ID, posts, live = followNewMarks) {
        savedNewPosts(emptyList(), entries.mapNotNull { news.marks[it.id] })[SAVED_SEARCHES_CODEX_ID].orEmpty()
    }
    content(CodexDetailDestinationState(
        codex = Codex(SAVED_SEARCHES_CODEX_ID, "Searches", 0), items = emptyList(), posts = posts,
        activeProfile = settings.activeRecommendationProfile(), availableSources = available,
        resolveUnknownAnimatedDurations = settings.contentFilters.resolveUnknownAnimatedDurations,
        savedSearchOwner = owner, savedSearches = entries, loading = feed.loading || reloading, newPostIds = newPostIds,
    ))
}
