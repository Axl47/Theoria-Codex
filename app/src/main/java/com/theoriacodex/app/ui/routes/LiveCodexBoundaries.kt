package com.theoriacodex.app.ui.routes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.theoriacodex.app.codex.CodexCollectionFilters
import com.theoriacodex.app.codex.CodexUsage
import com.theoriacodex.app.codex.FOLLOWED_CODEX_ID
import com.theoriacodex.app.codex.FollowedCodexViewModel
import com.theoriacodex.app.codex.LiveCodexFeedOwner
import com.theoriacodex.app.codex.LocalSavedCodexSessionOwner
import com.theoriacodex.app.codex.SAVED_SEARCHES_CODEX_ID
import com.theoriacodex.app.codex.SavedSearchesCodexViewModel
import com.theoriacodex.app.codex.rememberCodexPostDurations
import com.theoriacodex.app.codex.rememberCodexPostUsage
import com.theoriacodex.app.codex.rememberNewPostsReload
import com.theoriacodex.app.codex.rememberSortedCodexPosts
import com.theoriacodex.app.codex.savedCollectionFilters
import com.theoriacodex.app.codex.savedMarks
import com.theoriacodex.app.codex.selectFollowedCreators
import com.theoriacodex.app.codex.under
import com.theoriacodex.app.di.DataDependencies
import com.theoriacodex.app.di.FeatureDependencies
import com.theoriacodex.app.di.SourceDependencies
import com.theoriacodex.app.media.MediaDurationStates
import com.theoriacodex.app.ui.rememberCardMarks
import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.data.repository.NewPostMarks
import com.theoriacodex.domain.model.Codex
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey

@Composable
internal fun FollowedCodexBoundary(
    data: DataDependencies,
    sources: SourceDependencies,
    features: FeatureDependencies,
    settings: AppSettings,
    filters: FeedFabRestoreState,
    sort: CodexSortMode,
    durationStates: MediaDurationStates,
    followNewMarks: Boolean,
    content: @Composable (CodexDetailDestinationState) -> Unit,
) {
    val owner = viewModel<FollowedCodexViewModel>(
        viewModelStoreOwner = savedCodexSessionOwner(),
        factory = FollowedCodexViewModel.factory(
            sources.registry, data.cacheRepository, features.relatedPosts, data.fileMirrors, data.keptShelves.followed,
        ),
    )
    val selected = remember(settings.followedCreators, filters.followedSources, filters.followedAuthors) {
        selectFollowedCreators(settings.followedCreators, filters.followedSources.toSet(), filters.followedAuthors.toSet())
    }
    LiveCodexBoundary(
        data = data,
        sources = sources,
        settings = settings,
        codex = Codex(FOLLOWED_CODEX_ID, "Followed", 0),
        owner = owner,
        marks = selected.map { it.marks },
        sort = sort,
        durationStates = durationStates,
        followNewMarks = followNewMarks,
        syncKey = selected,
        filters = filters.savedCollectionFilters(),
        synchronize = { available, usage, durations ->
            owner.synchronize(selected, available, sort, usage, durations, settings.activeProfileId)
        },
    ) { state ->
        content(state.copy(followedOwner = owner, follows = settings.followedCreators, followAliases = settings.creatorAliases))
    }
}

@Composable
internal fun SavedSearchesCodexBoundary(
    data: DataDependencies,
    sources: SourceDependencies,
    features: FeatureDependencies,
    settings: AppSettings,
    filters: FeedFabRestoreState,
    sort: CodexSortMode,
    durationStates: MediaDurationStates,
    followNewMarks: Boolean,
    content: @Composable (CodexDetailDestinationState) -> Unit,
) {
    val entries = rememberRetained("saved-searches") { data.savedSearches.observeSavedSearches() }.value ?: return
    val news = rememberRetained("saved-search-new-posts") { data.uiRestoreRepository.observeSavedSearchNewPosts() }.value ?: return
    val owner = viewModel<SavedSearchesCodexViewModel>(
        viewModelStoreOwner = savedCodexSessionOwner(),
        factory = SavedSearchesCodexViewModel.factory(features.search, data.cacheRepository, features.relatedPosts,
            data.keptShelves.savedSearches, data.fileMirrors),
    )
    val selected = remember(entries, filters.excludedSavedSearches) {
        val excluded = filters.excludedSavedSearches.toSet()
        entries.filterNot { it.id in excluded }
    }
    LiveCodexBoundary(
        data = data,
        sources = sources,
        settings = settings,
        codex = Codex(SAVED_SEARCHES_CODEX_ID, "Searches", 0),
        owner = owner,
        marks = selected.mapNotNull { news.marks[it.id] },
        sort = sort,
        durationStates = durationStates,
        followNewMarks = followNewMarks,
        syncKey = selected to settings.runtime,
        filters = filters.savedCollectionFilters(),
        synchronize = { available, usage, durations ->
            owner.synchronize(selected, settings, available, sort, usage, durations, settings.activeProfileId)
        },
    ) { state ->
        content(state.copy(savedSearchOwner = owner, savedSearches = entries))
    }
}

@Composable
private fun savedCodexSessionOwner(): ViewModelStoreOwner =
    LocalSavedCodexSessionOwner.current ?: checkNotNull(LocalViewModelStoreOwner.current)

@Composable
private fun LiveCodexBoundary(
    data: DataDependencies,
    sources: SourceDependencies,
    settings: AppSettings,
    codex: Codex,
    owner: LiveCodexFeedOwner,
    marks: Collection<NewPostMarks>,
    sort: CodexSortMode,
    durationStates: MediaDurationStates,
    followNewMarks: Boolean,
    syncKey: Any,
    filters: CodexCollectionFilters,
    synchronize: (Set<SourceKey>, Map<String, CodexUsage>, Map<PostId, Long>) -> Unit,
    content: @Composable (CodexDetailDestinationState) -> Unit,
) {
    val searches = rememberRetained("saved-searches") { data.savedSearches.observeSavedSearches() }.value ?: return
    val searchMarks = rememberRetained("saved-search-new-posts") { data.uiRestoreRepository.observeSavedSearchNewPosts() }.value ?: return
    val available = sources.availableSources.collectAsStateWithLifecycle().value
    val usage = rememberCodexPostUsage(data.statisticsRepository, settings.activeProfileId, codex.codexId, sort)
    val feed = owner.state.collectAsStateWithLifecycle().value
    val reloading = rememberNewPostsReload(owner, feed, marks, followNewMarks)
    val shown = remember(feed.cards, filters) { feed.cards.under(filters) }
    val durations = rememberCodexPostDurations(shown, sort, durationStates, codex.codexId)
    LaunchedEffect(settings.activeProfileId, syncKey, available, sort, usage, durations) {
        if (usage != null) synchronize(available, usage, durations)
    }
    val posts = rememberSortedCodexPosts(codex.codexId, shown, sort, usage, durations, settings.activeProfileId).orEmpty()
    val followMarks = settings.followedCreators.map(FollowedCreator::marks)
    val saved = remember(followMarks, searches, searchMarks) {
        savedMarks(settings.followedCreators, searches.mapNotNull { searchMarks.marks[it.id] })
    }
    val links = data.fileMirrors.links.collectAsStateWithLifecycle().value
    val mirrors = remember(posts, links) {
        posts.associate { it.id to data.fileMirrors.copiesOf(it) - it.id }.filterValues { it.isNotEmpty() }
    }
    val cards = rememberCardMarks(data, codex.codexId, feed.copies, saved, mirrors, live = followNewMarks)
    val ids = remember(posts) { posts.map { it.id } }
    val newPostIds = remember(ids, cards) { cards.newCards(ids) }
    val settled = ids.isNotEmpty() || !feed.loading && feed.loadedAtEpochMs != null
    val newCardCount = remember(ids, cards, settled) { if (settled) cards.newCount(ids) else 0 }
    content(CodexDetailDestinationState(
        codex = codex, items = emptyList(), posts = posts,
        activeProfile = settings.activeRecommendationProfile(), availableSources = available,
        resolveUnknownAnimatedDurations = settings.contentFilters.resolveUnknownAnimatedDurations,
        loading = feed.loading || reloading, newPostIds = newPostIds, newCardCount = newCardCount, copies = feed.copies,
    ))
}
