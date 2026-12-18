package com.theoriacodex.app.ui.routes

import com.theoriacodex.app.di.SeriesDependencies
import androidx.compose.runtime.Composable
import com.theoriacodex.app.ui.components.FeedMarks
import com.theoriacodex.domain.adapter.CreatorBrowsing
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.core.net.toUri
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.theoriacodex.app.appshell.PendingIncomingUri
import com.theoriacodex.app.codex.LocalCodexSaveRelevanceLoader
import com.theoriacodex.app.codex.CodexCollectionSource
import com.theoriacodex.app.codex.CodexActionOptions
import com.theoriacodex.app.codex.CodexUsage
import com.theoriacodex.app.codex.FOLLOWED_CODEX_ID
import com.theoriacodex.app.codex.latestSaveTimes
import com.theoriacodex.app.codex.observeCodexLibraryUsage
import com.theoriacodex.app.codex.usesUsage
import com.theoriacodex.app.codex.storeOrder
import com.theoriacodex.app.codex.rememberSortedCodexPosts
import com.theoriacodex.app.codex.rememberCodexPostUsage
import com.theoriacodex.app.codex.rememberCodexPostDurations
import com.theoriacodex.app.media.MediaDurationStates
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import com.theoriacodex.app.codex.CodexCoverCandidate
import com.theoriacodex.app.codex.CodexMembers
import com.theoriacodex.app.codex.codexBelongsToProfile
import com.theoriacodex.app.codex.codexTakesSaves
import com.theoriacodex.app.di.DataDependencies
import com.theoriacodex.app.di.SourceDependencies
import com.theoriacodex.app.related.ViewerFeedOwner
import com.theoriacodex.app.related.ViewerFeedSnapshot
import com.theoriacodex.app.settings.AppLockRow
import com.theoriacodex.app.settings.SettingsPage
import com.theoriacodex.app.settings.SettingsScreen
import com.theoriacodex.app.settings.SettingsDiagnosticsEntry
import com.theoriacodex.app.settings.SettingsBackupEntry
import com.theoriacodex.app.settings.SettingsPicturesEntry
import com.theoriacodex.app.settings.SettingsSitesEntry
import com.theoriacodex.app.settings.StatsActions
import com.theoriacodex.app.settings.StatsWrappedEntry
import com.theoriacodex.app.settings.SettingsViewModel
import com.theoriacodex.app.source.creatorBrowsing
import com.theoriacodex.app.source.mediaLookupSources
import com.theoriacodex.app.ui.findActivity
import com.theoriacodex.app.sourceauth.CredentialStoreRecoveryState
import com.theoriacodex.app.viewer.MediaLookupSources
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.followedUnitCount
import com.theoriacodex.data.repository.FavoriteTagEntry
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.data.repository.RecentActivityEntry
import com.theoriacodex.data.repository.RecentPostEntry
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.RecommendationProfile
import com.theoriacodex.data.repository.SettingsRepository
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.Codex
import com.theoriacodex.domain.model.CodexItem
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.GalleryReadingMode
import kotlinx.coroutines.flow.StateFlow
import com.theoriacodex.app.di.extensionAlertsOrNone

internal data class BrowsingDestinationState(
    val settings: AppSettings,
    val activeProfile: RecommendationProfile,
    val availableSources: Set<SourceKey>,
    val creatorBrowsing: CreatorBrowsing,
    val mediaLookup: MediaLookupSources,
    val likedPostIds: Set<PostId>,
    val activeProfileLikesCount: Int,
    val favoriteTags: List<FavoriteTagEntry>,
    val savedPostIds: Set<PostId>,
    val watchedPostIds: Set<PostId>,
    val galleryReadingModes: Map<PostId, GalleryReadingMode> = emptyMap(),
) {
    fun feedMarks(pendingLikes: Set<PostId> = emptySet()) = FeedMarks(likedPostIds, savedPostIds, watchedPostIds, pendingLikes)
}

internal data class RecentsDestinationState(
    val watchedPosts: List<RecentPostEntry>,
    val codexPosts: List<RecentPostEntry>,
    val searches: List<RecentSearchEntry>,
    val activity: List<RecentActivityEntry>,
    val likedPostIds: Set<PostId>,
)

internal data class CodexDestinationState(
    val allCodices: List<Codex>,
    val visibleCodices: List<Codex>,
    val activeProfile: RecommendationProfile,
    val itemCounts: Map<String, Int>,
    val coverCandidates: Map<String, List<CodexCoverCandidate>>,
    val observeActionOptions: (String) -> Flow<CodexActionOptions>,
    val observeCleaningMatches: (String, List<String>) -> Flow<Map<String, Set<PostId>>>,
    val librarySort: com.theoriacodex.data.repository.CodexLibrarySort,
    val libraryUsage: Map<String, CodexUsage>?,
)

internal data class CodexDetailDestinationState(
    val codex: Codex?,
    val items: List<CodexItem>,
    val posts: List<Post>,
    val activeProfile: RecommendationProfile,
    val availableSources: Set<SourceKey>,
    val resolveUnknownAnimatedDurations: Boolean,
    val savedSearchOwner: com.theoriacodex.app.codex.SavedSearchesCodexViewModel? = null,
    val savedSearches: List<com.theoriacodex.data.repository.SavedSearchEntry> = emptyList(),
    val followedOwner: com.theoriacodex.app.codex.FollowedCodexViewModel? = null,
    val follows: List<com.theoriacodex.data.repository.FollowedCreator> = emptyList(),
    val followAliases: List<List<com.theoriacodex.domain.model.CreatorProfile>> = emptyList(),
    val loading: Boolean = false,
    val likedPostIds: Set<PostId> = emptySet(),
    val newPostIds: Set<PostId> = emptySet(),
)

internal data class SaveToCodexDestinationState(
    val settings: AppSettings,
    val activeProfile: RecommendationProfile,
    val codicesByProfile: Map<String, List<Codex>>,
    val itemCounts: Map<String, Int>,
    val coverCandidates: Map<String, List<CodexCoverCandidate>>,
    val relevanceScores: Map<String, Double>,
    val containingCodexIds: Set<String>,
    val libraryUsage: Map<String, CodexUsage>,
    val lastSavedAt: Map<String, Long>,
)

internal data class ViewerDestinationState(
    val browsing: BrowsingDestinationState,
    val feeds: Map<ViewerStreamSource, ViewerFeedSnapshot>,
)

@Composable
internal fun <T> DestinationStateBoundary(
    state: State<T>,
    content: @Composable (T) -> Unit,
) {
    val currentContent = rememberUpdatedState(content)
    currentContent.value(state.value)
}

@Composable
internal fun BrowsingDestinationStateBoundary(
    data: DataDependencies,
    sources: SourceDependencies,
    content: @Composable (BrowsingDestinationState) -> Unit,
) {
    val metadata = browsingMetadataOwner(data).state.collectAsStateWithLifecycle().value ?: return
    val settings = metadata.settings
    val activeProfile = settings.activeRecommendationProfile()
    val available by sources.availableSources.collectAsStateWithLifecycle()
    content(BrowsingDestinationState(
        settings = settings,
        activeProfile = activeProfile,
        availableSources = available,
        creatorBrowsing = remember(sources.registry, available) {
            sources.registry.creatorBrowsing(available)
        },
        mediaLookup = remember(sources.registry, available) { sources.registry.mediaLookupSources() },
        likedPostIds = metadata.likedPostIds,
        activeProfileLikesCount = metadata.likedPostIds.size,
        favoriteTags = remember(settings.favoriteTagsByProfile, activeProfile.profileId) {
            settings.favoriteTagsByProfile[activeProfile.profileId].orEmpty()
        },
        savedPostIds = metadata.savedPostIds,
        watchedPostIds = metadata.watchedPostIds,
        galleryReadingModes = metadata.galleryReadingModes,
    ))
}

@Composable
internal fun RecentsDestinationStateBoundary(
    data: DataDependencies,
    loading: @Composable () -> Unit = {},
    content: @Composable (RecentsDestinationState) -> Unit,
) {
    val recentState = browsingMetadataOwner(data).recents.collectAsStateWithLifecycle().value ?: return loading()
    content(recentState)
}

@Composable
internal fun browsingMetadataOwner(data: DataDependencies): BrowsingMetadataViewModel = viewModel(
    viewModelStoreOwner = activityViewModelStoreOwner(),
    key = "browsing-metadata",
) {
    BrowsingMetadataViewModel(data.settingsRepository, data.likesRepository, data.codexRepository, data.recentsRepository, mirrors = data.fileMirrors,
        galleryReadingModes = data.galleryReadingModes, pictureHashes = data.visualSignatures.observePictureHashes())
}

@Composable
internal fun activityViewModelStoreOwner(): ViewModelStoreOwner =
    LocalContext.current.findActivity() as? ViewModelStoreOwner ?: checkNotNull(LocalViewModelStoreOwner.current)

@Composable
internal fun CodexDestinationStateBoundary(
    data: DataDependencies,
    sources: SourceDependencies,
    savedSortFor: (String) -> CodexSortMode = { CodexSortMode.NEWEST_SAVED },
    members: CodexMembers? = null,
    content: @Composable (CodexDestinationState) -> Unit,
) {
    val settingsState = rememberRetained("settings") { data.settingsRepository.observeSettings() }
    val settings = settingsState.value ?: return
    val codicesState = rememberRetained("codices") { data.codexRepository.observeCodices() }
    val availableSourcesState = sources.availableSources.collectAsStateWithLifecycle()
    val codices = codicesState.value ?: return
    val savedSearches = rememberRetained("saved-searches") { data.savedSearches.observeSavedSearches() }.value ?: return
    val availableSources = availableSourcesState.value
    val source = remember(data.codexRepository, data.storageDirectory, data.cacheRepository) {
        CodexCollectionSource(data.codexRepository, data.storageDirectory, data.cacheRepository)
    }
    DestinationStateBoundary(settingsState) {
        val profile = settings.activeRecommendationProfile()
        val visible = remember(codices, profile.profileId) {
            codices.filter { codexBelongsToProfile(it.codexId, profile.profileId) }
        }
        val stored = rememberCodexCollection(data)
        val smart = members?.let { engine ->
            remember(source, engine, profile.profileId) { source.observeSmart(engine, profile.profileId) }
                .collectAsStateWithLifecycle(null).value
        }
        val collection = remember(stored, smart) {
            smart?.let { stored.copy(itemCounts = stored.itemCounts + it.itemCounts, coverCandidates = stored.coverCandidates + it.coverCandidates) } ?: stored
        }
        val itemCounts = remember(collection.itemCounts, visible) {
            visible.mapNotNull { codex -> collection.itemCounts[codex.codexId]?.let { codex.codexId to it } }.toMap()
        }
        val observeActions = remember(source, availableSources) {
            { id: String -> source.observeActionOptions(id, availableSources) }
        }
        CodexContentWarmUp(data, itemCounts.filterKeys(ProfileLibraryIds::holdsItems), savedSortFor)
        val libraryUsage = if (settings.codexLibrarySort.usesUsage) {
            key(profile.profileId) {
                rememberRetained("library-usage:${profile.profileId}") {
                    data.statisticsRepository.observeCodexLibraryUsage(profile.profileId)
                }.value
            }
        } else {
            null
        }
        content(
            CodexDestinationState(
                allCodices = codices,
                visibleCodices = visible,
                activeProfile = profile,
                itemCounts = itemCounts + (FOLLOWED_CODEX_ID to settings.followedUnitCount()) +
                    (com.theoriacodex.app.codex.SAVED_SEARCHES_CODEX_ID to savedSearches.size),
                coverCandidates = collection.coverCandidates,
                observeActionOptions = observeActions,
                observeCleaningMatches = source::observeCleaningMatches,
                librarySort = settings.codexLibrarySort,
                libraryUsage = libraryUsage,
            ),
        )
    }
}

@Composable
internal fun CodexDetailDestinationStateBoundary(
    codexId: String,
    sortMode: CodexSortMode,
    data: DataDependencies,
    sources: SourceDependencies,
    features: com.theoriacodex.app.di.FeatureDependencies,
    fabRestoreState: com.theoriacodex.data.repository.FeedFabRestoreState,
    durationStates: MediaDurationStates = MediaDurationStates.EMPTY,
    followNewMarks: Boolean = false,
    content: @Composable (CodexDetailDestinationState) -> Unit,
) {
    val metadata = browsingMetadataOwner(data).state.collectAsStateWithLifecycle().value ?: return
    val render: @Composable (CodexDetailDestinationState) -> Unit = { state ->
        content(state.copy(likedPostIds = if (state.activeProfile.profileId == metadata.settings.activeProfileId)
            metadata.likedPostIds else emptySet()))
    }
    if (codexId == com.theoriacodex.app.codex.SAVED_SEARCHES_CODEX_ID) {
        SavedSearchesCodexBoundary(data, sources, features, metadata.settings, fabRestoreState, sortMode, durationStates, followNewMarks, render)
        return
    }
    if (codexId == com.theoriacodex.app.codex.FOLLOWED_CODEX_ID) {
        FollowedCodexDestinationStateBoundary(data, sources, features, metadata.settings, fabRestoreState, sortMode, durationStates, followNewMarks, render)
        return
    }
    val content = rememberCodexContentFlows()
    val lookup by rememberRetained(codexLookupKey(codexId), content) { codexLookupFlow(data, codexId) }
    val items by rememberRetained(codexItemsKey(codexId), content) { data.codexRepository.observeCodexItems(codexId) }
    val storeSort = sortMode.storeOrder
    val storedPosts by rememberRetained(codexPostsKey(codexId, storeSort), content) { codexPostsFlow(data, codexId, storeSort) }
    val statisticsProfileId = ProfileLibraryIds.statisticsOwner(codexId, metadata.settings.activeProfileId)
    val usage = rememberCodexPostUsage(data.statisticsRepository, statisticsProfileId, codexId, sortMode)
    val sortedPosts = rememberSortedCodexPosts(codexId, storedPosts, sortMode, usage, durationStates, statisticsProfileId)
    val shownPosts = remember(statisticsProfileId, codexId) { ShownPosts() }
    sortedPosts?.let { shownPosts.latest = it }
    val posts = shownPosts.latest
    val available by sources.availableSources.collectAsStateWithLifecycle()
    val settings = metadata.settings
    render(
        CodexDetailDestinationState(
            codex = lookup?.codex.takeIf { posts != null },
            items = items.orEmpty(),
            posts = posts.orEmpty(),
            activeProfile = settings.activeRecommendationProfile(),
            availableSources = available,
            resolveUnknownAnimatedDurations = settings.contentFilters.resolveUnknownAnimatedDurations,
            loading = lookup == null || posts == null,
        ),
    )
}

private fun codexLookupKey(codexId: String) = "codex:$codexId"
private fun codexItemsKey(codexId: String) = "items:$codexId"
private fun codexPostsKey(codexId: String, sort: CodexSortMode) = "posts:$codexId:$sort"
private fun codexLookupFlow(data: DataDependencies, codexId: String) = data.codexRepository.observeCodex(codexId).map(::CodexLookup)
private fun codexPostsFlow(data: DataDependencies, codexId: String, sort: CodexSortMode) =
    data.codexRepository.observeCodexPosts(codexId, sort)
        .onEach { posts -> posts.forEach { data.statisticsRepository.recordPostAvailable(it) } }

private const val WARM_CODEX_MIN_ITEMS = 200
private const val WARM_CODEX_LIMIT = 2

@Composable
private fun CodexContentWarmUp(data: DataDependencies, itemCounts: Map<String, Int>, savedSortFor: (String) -> CodexSortMode) {
    val content = rememberCodexContentFlows()
    val largest = remember(itemCounts) {
        itemCounts.entries.filter { it.value >= WARM_CODEX_MIN_ITEMS }.sortedByDescending { it.value }
            .take(WARM_CODEX_LIMIT).map { it.key }
    }
    val currentSavedSortFor by rememberUpdatedState(savedSortFor)
    largest.forEach { codexId ->
        key(codexId) {
            LaunchedEffect(content) {
                val sort = currentSavedSortFor(codexId).storeOrder
                merge(
                    content.retain(codexLookupKey(codexId)) { codexLookupFlow(data, codexId) },
                    content.retain(codexItemsKey(codexId)) { data.codexRepository.observeCodexItems(codexId) },
                    content.retain(codexPostsKey(codexId, sort)) { codexPostsFlow(data, codexId, sort) },
                ).collect()
            }
        }
    }
}

private data class CodexLookup(val codex: Codex?)

private class ShownPosts {
    var latest: List<Post>? = null
}

@Composable
internal fun SaveToCodexDestinationStateBoundary(
    data: DataDependencies,
    posts: List<Post>,
    searchQuery: com.theoriacodex.domain.model.Query? = null,
    content: @Composable (SaveToCodexDestinationState) -> Unit,
) {
    val settings = browsingMetadataOwner(data).state.collectAsStateWithLifecycle().value?.settings ?: return
    val stored = rememberRetained("save-codices") { data.codexRepository.observeCodices() }.value ?: return
    val codices = remember(stored) { stored.filter { ProfileLibraryIds.holdsItems(it.codexId) } }
    val collectionIds = remember(codices) { codices.mapTo(linkedSetOf(), Codex::codexId) }
    val collection = rememberCodexCollection(data)
    val containingCodexIds = remember(data.codexRepository, codices, posts) {
        CodexCollectionSource(data.codexRepository, data.storageDirectory, data.cacheRepository)
            .observeContainingCodexIds(codices.mapTo(linkedSetOf(), Codex::codexId), posts)
    }.collectAsStateWithLifecycle(initialValue = emptySet())
    val relevanceLoader = LocalCodexSaveRelevanceLoader.current
    val relevance = if (relevanceLoader != null) {
        remember(relevanceLoader, posts, searchQuery) {
            relevanceLoader.observe(posts, searchQuery, analyse = true)
        }.collectAsStateWithLifecycle(remember(relevanceLoader, posts, searchQuery) { relevanceLoader.latest(posts, searchQuery) })
    } else {
        remember(data.codexRepository, codices, posts, searchQuery) {
            CodexCollectionSource(data.codexRepository, data.storageDirectory, data.cacheRepository)
                .observeSaveRelevance(codices.mapTo(linkedSetOf(), Codex::codexId), posts, searchQuery)
        }.collectAsStateWithLifecycle(initialValue = emptyMap())
    }
    val libraryUsage = produceState(emptyMap<String, CodexUsage>(), data.statisticsRepository, settings.recommendationProfiles) {
        value = settings.recommendationProfiles.fold(emptyMap()) { usage, profile ->
            usage + data.statisticsRepository.observeCodexLibraryUsage(profile.profileId).first()
                .filterKeys { codexBelongsToProfile(it, profile.profileId) }
        }
    }
    val lastSavedAt = produceState(emptyMap<String, Long>(), data.codexRepository, collectionIds) {
        value = latestSaveTimes(collectionIds.associateWith { id -> data.codexRepository.observeCodexItems(id).first() })
    }
    val activeProfile = settings.activeRecommendationProfile()
    content(
        SaveToCodexDestinationState(
            settings = settings,
            activeProfile = activeProfile,
            codicesByProfile = remember(codices, settings.recommendationProfiles) {
                settings.recommendationProfiles.associate { profile ->
                    profile.profileId to codices.filter { codexTakesSaves(it.codexId, profile.profileId) }
                }
            },
            itemCounts = collection.itemCounts,
            coverCandidates = collection.coverCandidates,
            relevanceScores = relevance.value,
            containingCodexIds = containingCodexIds.value,
            libraryUsage = libraryUsage.value,
            lastSavedAt = lastSavedAt.value,
        ),
    )
}

@Composable
internal fun SettingsDestinationStateBoundary(
    owner: SettingsViewModel,
    storageSummary: String? = null,
    sites: SettingsSitesEntry? = null,
    backup: SettingsBackupEntry? = null,
    pictures: SettingsPicturesEntry? = null,
    statsActions: StatsActions = StatsActions(),
    diagnostics: SettingsDiagnosticsEntry? = null,
    storageTools: (@Composable () -> Unit)? = null,
    series: SeriesDependencies? = null,
    onClose: () -> Unit = {},
    closesFrom: SettingsPage = SettingsPage.HOME,
    onOpenExtensions: (() -> Unit)? = null,
) {
    val state = owner.state.collectAsStateWithLifecycle()
    val statistics = owner.statistics.collectAsStateWithLifecycle()
    val wrappedState = owner.wrappedEntry.collectAsStateWithLifecycle()
    val wrapped = remember(owner, wrappedState.value) {
        StatsWrappedEntry(wrappedState.value, owner::loadWrappedRecap, owner::loadYearShareBundle)
    }
    val alerts = series.extensionAlertsOrNone.collectAsStateWithLifecycle()
    DestinationStateBoundary(state) {
        SettingsScreen(
            state = it, onAction = owner::onAction, statistics = statistics.value,
            storageSummary = storageSummary, sites = sites, backup = backup, pictures = pictures, statsActions = statsActions,
            wrapped = wrapped,
            diagnostics = diagnostics,
            storageTools = storageTools, showSeries = series != null, appLock = { AppLockRow() }, onClose = onClose, closesFrom = closesFrom,
            onOpenExtensions = onOpenExtensions, extensionAlerts = alerts.value,
        )
    }
}

@Composable
internal fun CredentialRecoveryOverlay(
    owner: SettingsViewModel,
    recoveryState: StateFlow<CredentialStoreRecoveryState>,
    content: @Composable (show: Boolean) -> Unit,
) {
    val settingsState = owner.state.collectAsStateWithLifecycle()
    val recovery = recoveryState.collectAsStateWithLifecycle()
    content(
        settingsState.value.accounts.showRecoveryDialog &&
            recovery.value == CredentialStoreRecoveryState.ReconnectRequired,
    )
}

@Composable
internal fun PixivAuthorizationCallbackEffect(
    pending: PendingIncomingUri?,
    sources: SourceDependencies,
    onConsumed: (PendingIncomingUri) -> Unit,
    onCompleted: (String?) -> Unit,
) {
    val recovery = sources.accounts.recoveryState.collectAsStateWithLifecycle()
    LaunchedEffect(recovery.value, pending) {
        val callback = pending ?: return@LaunchedEffect
        if (recovery.value != CredentialStoreRecoveryState.Ready) return@LaunchedEffect
        val result = sources.pixivAuthController.handleAuthorizationCallback(callback.value.toUri())
        onConsumed(callback)
        onCompleted(
            if (result.isSuccess) null else result.exceptionOrNull()?.message ?: "Unknown error",
        )
    }
}

@Composable
internal fun ViewerDestinationStateBoundary(
    data: DataDependencies,
    sources: SourceDependencies,
    feedOwners: List<ViewerFeedOwner>,
    content: @Composable (ViewerDestinationState) -> Unit,
) {
    BrowsingDestinationStateBoundary(data, sources) { browsing ->
        val feeds = feedOwners.associate { owner ->
            key(owner) {
                owner.streamSource to remember(owner) { owner.viewerFeedChanges }
                    .collectAsStateWithLifecycle(owner.viewerFeed).value
            }
        }
        content(ViewerDestinationState(browsing = browsing, feeds = feeds))
    }
}

@Composable
internal fun ActiveProfileCoordinationEffect(
    settingsRepository: SettingsRepository,
    onProfileChanged: suspend (RecommendationProfile) -> Unit,
) {
    val settingsFlow = remember(settingsRepository) { settingsRepository.observeSettings() }
    val settings = settingsFlow.collectAsStateWithLifecycle(initialValue = null).value ?: return
    val profile = settings.activeRecommendationProfile()
    LaunchedEffect(profile.profileId, profile.name) { onProfileChanged(profile) }
}

internal fun AppSettings.activeRecommendationProfile(): RecommendationProfile {
    return recommendationProfiles.firstOrNull { it.profileId == activeProfileId }
        ?: recommendationProfiles.firstOrNull()
        ?: RecommendationProfile(profileId = "profile-main", name = "Main")
}

@Composable
private fun FollowedCodexDestinationStateBoundary(
    data: DataDependencies,
    sources: SourceDependencies,
    features: com.theoriacodex.app.di.FeatureDependencies,
    settings: AppSettings,
    filters: com.theoriacodex.data.repository.FeedFabRestoreState,
    sort: CodexSortMode,
    durationStates: MediaDurationStates,
    followNewMarks: Boolean,
    content: @Composable (CodexDetailDestinationState) -> Unit,
) {
    val available = sources.availableSources.collectAsStateWithLifecycle().value
    val owner = androidx.lifecycle.viewmodel.compose.viewModel<com.theoriacodex.app.codex.FollowedCodexViewModel>(
        viewModelStoreOwner = com.theoriacodex.app.codex.LocalSavedCodexSessionOwner.current
            ?: checkNotNull(androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner.current),
        factory = com.theoriacodex.app.codex.FollowedCodexViewModel.factory(sources.registry, data.cacheRepository, features.relatedPosts, data.fileMirrors),
    )
    val selected = remember(settings.followedCreators, filters.followedSources, filters.followedAuthors) {
        com.theoriacodex.app.codex.selectFollowedCreators(
            settings.followedCreators, filters.followedSources.toSet(), filters.followedAuthors.toSet(),
        )
    }
    val usage = rememberCodexPostUsage(data.statisticsRepository, settings.activeProfileId, FOLLOWED_CODEX_ID, sort)
    val feed = owner.state.collectAsStateWithLifecycle().value
    val reloading = com.theoriacodex.app.codex.rememberNewPostsReload(owner, feed, selected.map { it.marks }, followNewMarks)
    val durations = rememberCodexPostDurations(feed.posts, sort, durationStates, FOLLOWED_CODEX_ID)
    androidx.compose.runtime.LaunchedEffect(settings.activeProfileId, selected, available, sort, usage, durations) {
        if (usage != null) owner.synchronize(selected, available, sort, usage, durations)
    }
    val posts = rememberSortedCodexPosts(FOLLOWED_CODEX_ID, feed.posts, sort, usage, durations, settings.activeProfileId).orEmpty()
    val newPostIds = com.theoriacodex.app.ui.rememberNewPostMarkers(data, FOLLOWED_CODEX_ID, posts, live = followNewMarks) {
        com.theoriacodex.app.codex.savedNewPosts(settings.followedCreators)[FOLLOWED_CODEX_ID].orEmpty()
    }
    content(CodexDetailDestinationState(
        codex = Codex(com.theoriacodex.app.codex.FOLLOWED_CODEX_ID, "Followed", 0),
        items = emptyList(), posts = posts, activeProfile = settings.activeRecommendationProfile(),
        availableSources = available,
        resolveUnknownAnimatedDurations = settings.contentFilters.resolveUnknownAnimatedDurations,
        followedOwner = owner, follows = settings.followedCreators, followAliases = settings.creatorAliases, loading = feed.loading || reloading, newPostIds = newPostIds,
    ))
}
