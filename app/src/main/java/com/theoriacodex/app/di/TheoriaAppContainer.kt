package com.theoriacodex.app.di

import com.theoriacodex.app.viewer.ViewerQueue
import com.theoriacodex.app.network.AppHttpClients
import android.content.Context
import android.util.Log
import androidx.core.net.toUri
import com.theoriacodex.app.backup.AndroidAutoBackupFolder
import com.theoriacodex.app.backup.AutoBackupWorkflow
import com.theoriacodex.app.backup.SharedPreferencesAutoBackupStore
import com.theoriacodex.app.BuildConfig
import com.theoriacodex.app.TheoriaApplication
import com.theoriacodex.app.creator.CreatorProfileCoordinator
import com.theoriacodex.app.customsites.CustomSitesController
import com.theoriacodex.app.extensions.ExtensionSites
import com.theoriacodex.app.extensions.ExtensionSourceHost
import com.theoriacodex.app.customsites.SharedPreferencesBuiltInAgentStore
import com.theoriacodex.app.customsites.SiteCookieBridge
import com.theoriacodex.app.media.BoundedMediaDurationProbe
import com.theoriacodex.app.media.MediaDurationAcquisitionEngine
import com.theoriacodex.app.media.MediaDurationCoordinator
import com.theoriacodex.app.media.OfflineAwareCacheRepository
import com.theoriacodex.app.media.OfflineMediaAcquisition
import com.theoriacodex.app.media.OfflineMediaCoordinator
import com.theoriacodex.app.media.SeriesHttpTransport
import com.theoriacodex.app.media.PostDownloads
import com.theoriacodex.app.media.codexOfflineOwner
import com.theoriacodex.app.media.holdsMotion
import com.theoriacodex.app.media.pictureHashAt
import com.theoriacodex.app.media.removeProfile
import com.theoriacodex.app.media.postStillImageCandidate
import com.theoriacodex.app.media.stillWantedOffline
import com.theoriacodex.app.series.ChapterPictures
import com.theoriacodex.app.codex.KeptShelfPages
import com.theoriacodex.app.codex.LikesCodexSyncService
import com.theoriacodex.app.codex.followSavedSearchQueries
import com.theoriacodex.app.codex.transfer.CodexTransferService
import com.theoriacodex.app.recommend.ForYouCoordinator
import com.theoriacodex.app.recommend.PictureEvidence
import com.theoriacodex.app.recommend.SharedTagAffinity
import com.theoriacodex.app.recommend.shareTagAffinityInputs
import com.theoriacodex.app.comments.CommentsLoader
import com.theoriacodex.app.comments.CommentsLoading
import com.theoriacodex.app.related.RelatedPostsLoader
import com.theoriacodex.app.search.TagCountCoordinator
import com.theoriacodex.app.search.FileBackedTagSuggestionStore
import com.theoriacodex.app.search.SearchCoordinator
import com.theoriacodex.app.search.loadSeedTagSuggestions
import com.theoriacodex.app.statistics.AppUsageTracker
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.source.exposedRealSources
import com.theoriacodex.app.sourceauth.AndroidSecureSourceCredentialsStore
import com.theoriacodex.app.sourceauth.AndroidPixivPkceSessionStore
import com.theoriacodex.app.sourceauth.ObservableSourceAccountStore
import com.theoriacodex.app.sourceauth.PixivPkceController
import com.theoriacodex.app.sourceauth.SourceAccountStore
import com.theoriacodex.app.ui.components.SeenPosts
import com.theoriacodex.app.update.ApkDownloadManager
import com.theoriacodex.app.update.ApkUpdateValidator
import com.theoriacodex.app.update.FileBackedUpdateStateStore
import com.theoriacodex.app.update.GitHubReleaseFeedClient
import com.theoriacodex.app.update.AppUpdater
import com.theoriacodex.app.viewer.PixivUgoiraClient
import com.theoriacodex.app.viewer.videoPlaybackInfrastructure
import com.theoriacodex.data.repository.CacheRepository
import com.theoriacodex.data.repository.CodexRepository
import com.theoriacodex.data.repository.FirstPageStore
import com.theoriacodex.app.codex.CodexCleaningService
import com.theoriacodex.data.repository.CodexLikesTransactions
import com.theoriacodex.data.repository.FileBackedCacheRepository
import com.theoriacodex.data.repository.FileBackedForYouLaneDialsRepository
import com.theoriacodex.data.repository.FileBackedQueryRepository
import com.theoriacodex.data.repository.ForYouLaneDialsRepository
import com.theoriacodex.data.repository.InMemoryForYouLaneDialsRepository
import com.theoriacodex.data.repository.DataStoreSettingsRepository
import com.theoriacodex.data.repository.DataStoreSiteProfileRepository
import com.theoriacodex.data.repository.DataStoreStatisticsRepository
import com.theoriacodex.data.repository.DataStoreUiRestoreRepository
import com.theoriacodex.data.repository.LikesRepository
import com.theoriacodex.data.repository.MediaDurationRepository
import com.theoriacodex.data.repository.QueryRepository
import com.theoriacodex.data.repository.RecentsRepository
import com.theoriacodex.data.repository.ReadingPositionRepository
import com.theoriacodex.data.repository.GalleryReadingModeRepository
import com.theoriacodex.data.repository.FileBackedGalleryReadingModeRepository
import com.theoriacodex.data.repository.InMemoryGalleryReadingModeRepository
import com.theoriacodex.data.repository.FileBackedReadingPositionRepository
import com.theoriacodex.data.repository.InMemoryReadingPositionRepository
import com.theoriacodex.data.repository.FileBackedSavedSearchRepository
import com.theoriacodex.data.repository.InMemorySavedSearchRepository
import com.theoriacodex.data.repository.SavedSearchRepository
import com.theoriacodex.data.repository.SavedSearchEntry
import com.theoriacodex.data.repository.OfflineMediaStore
import com.theoriacodex.data.repository.OfflinePendingJobStore
import com.theoriacodex.data.repository.ProfileBackupService
import com.theoriacodex.data.repository.ProfileDeletionService
import com.theoriacodex.data.repository.ProfileLibraryWriteGuard
import com.theoriacodex.data.repository.SettingsRepository
import com.theoriacodex.data.repository.StatisticsRepository
import com.theoriacodex.data.repository.UiRestoreRepository
import com.theoriacodex.data.storage.WriteBehind
import com.theoriacodex.data.storage.CorruptionRecovery
import com.theoriacodex.data.storage.FileStoreRecoveryRegistry
import com.theoriacodex.data.storage.whenOpened
import com.theoriacodex.data.android.room.RoomCodexLikesRepository
import com.theoriacodex.data.android.room.RoomForYouVerdictRepository
import com.theoriacodex.data.android.room.RoomDescriptionVectorRepository
import com.theoriacodex.data.android.room.RoomVisualSignatureRepository
import com.theoriacodex.data.repository.ForYouVerdictRepository
import com.theoriacodex.data.repository.VisualSignatureRepository
import com.theoriacodex.app.media.LibraryPictureBackfill
import com.theoriacodex.app.vision.AppPictures
import com.theoriacodex.app.vision.activeLibraryScope
import com.theoriacodex.app.vision.appPictures
import com.theoriacodex.app.vision.keepLibraryPicturesScheduled
import com.theoriacodex.domain.vision.DescriptionSearch
import com.theoriacodex.domain.vision.PictureLikeness
import com.theoriacodex.domain.vision.PictureTags
import com.theoriacodex.data.android.room.RoomMediaDurationRepository
import com.theoriacodex.data.android.room.RoomRecentsRepository
import com.theoriacodex.data.android.room.RoomSeriesRepository
import com.theoriacodex.data.android.room.RoomSeriesShelves
import com.theoriacodex.data.android.room.RoomProfileBackupStore
import com.theoriacodex.data.android.room.openProfileLibrary
import com.theoriacodex.data.android.room.TheoriaRoomDatabase
import com.theoriacodex.app.post.FileMirrorIndex
import com.theoriacodex.domain.adapter.SourceAdapterRegistry
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.series.SourceAvailability
import com.theoriacodex.domain.source.SiteProfile
import com.theoriacodex.sources.RealAdapterRegistry
import com.theoriacodex.sources.custom.CustomSiteHttpClient
import com.theoriacodex.sources.http.HostOutageTracker
import com.theoriacodex.sources.http.RateLimitRetry
import com.theoriacodex.sources.http.SiteHealthCheck
import com.theoriacodex.app.media.isMediaNetworkMetered
import com.theoriacodex.app.media.stillPreview
import com.theoriacodex.app.source.PostResolutionFlights
import com.theoriacodex.sources.custom.SiteFamilyRegistry
import com.theoriacodex.sources.custom.SiteProber
import com.theoriacodex.sources.http.DefaultSourceHttpClient
import com.theoriacodex.sources.http.holdingRateLimits
import com.theoriacodex.sources.pixiv.PixivAuthApi
import com.theoriacodex.sources.pixiv.PixivTokenCoordinator
import com.theoriacodex.sources.pixiv.PixivUgoiraMetadataCache
import com.theoriacodex.app.library.LibrarySectionStore
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import com.theoriacodex.app.checks.currentUnitIds
import com.theoriacodex.app.checks.observeUnitIds
import com.theoriacodex.app.series.anyExtensionsToRefresh
import com.theoriacodex.app.series.anythingToCheck
import com.theoriacodex.app.series.keepSeriesUpdatesScheduled
import com.theoriacodex.app.series.SeriesDownloadScheduler
import com.theoriacodex.app.series.followDownloadsWaiting
import com.theoriacodex.data.checks.UnitAlerts
import com.theoriacodex.data.repository.SeriesDownloads
import com.theoriacodex.data.repository.WaitsForWifi
import com.theoriacodex.data.repository.reclaimStrandedProfiles

data class DataDependencies(
    val storageDirectory: File,
    val codexRepository: CodexRepository,
    val likesRepository: LikesRepository,
    val queryRepository: QueryRepository,
    val recentsRepository: RecentsRepository,
    val settingsRepository: SettingsRepository,
    val statisticsRepository: StatisticsRepository,
    val cacheRepository: CacheRepository,
    val uiRestoreRepository: UiRestoreRepository,
    val mediaDurationRepository: MediaDurationRepository,
    val recoveredStores: StateFlow<List<CorruptionRecovery>>,
    val readingPositions: ReadingPositionRepository = InMemoryReadingPositionRepository(),
    val galleryReadingModes: GalleryReadingModeRepository = InMemoryGalleryReadingModeRepository(),
    val savedSearches: SavedSearchRepository = InMemorySavedSearchRepository(),
    val fileMirrors: FileMirrorIndex = FileMirrorIndex(),
    val librarySections: LibrarySectionStore = LibrarySectionStore(uiRestoreRepository),
    val homeTabs: HomeTabStore = HomeTabStore(uiRestoreRepository, librarySections),
    val forYouVerdicts: ForYouVerdictRepository,
    val forYouLaneDials: ForYouLaneDialsRepository = InMemoryForYouLaneDialsRepository(),
    val visualSignatures: VisualSignatureRepository,
    private val writeBehind: WriteBehind,
    val seenPosts: SeenPosts = SeenPosts(),
    val unitAlerts: UnitAlerts = UnitAlerts(uiRestoreRepository),
    val keptShelves: KeptShelfPages = KeptShelfPages(),
    val clearFirstPages: suspend () -> Unit = {},
) {
    suspend fun flushPendingWrites() = writeBehind.flushAll()
}

data class SourceDependencies(
    val accounts: SourceAccountStore,
    val pixivAuthApi: PixivAuthApi,
    val pixivAuthController: PixivPkceController,
    val pixivUgoiraClient: PixivUgoiraClient,
    val registry: SourceAdapterRegistry,
    val availableSources: StateFlow<Set<SourceKey>>,
    val networkOnline: StateFlow<Boolean> = kotlinx.coroutines.flow.MutableStateFlow(true),
    val pixivTokens: PixivTokenCoordinator = PixivTokenCoordinator(accounts, pixivAuthApi),
    val outages: HostOutageTracker = HostOutageTracker(),
    val healthCheck: SiteHealthCheck = SiteHealthCheck(outages),
    val warmConnections: suspend () -> Unit = {},
    val postResolutions: PostResolutionFlights = PostResolutionFlights(),
)

data class UpdateDependencies(
    val updater: AppUpdater,
    val enabled: Boolean,
)

data class FeatureDependencies(
    val search: SearchCoordinator,
    val forYou: ForYouCoordinator,
    val tagAffinity: SharedTagAffinity,
    val relatedPosts: RelatedPostsLoader,
    val comments: CommentsLoading,
    val creatorProfile: CreatorProfileCoordinator,
    val mediaDurationCoordinator: MediaDurationCoordinator,
    val appUsageTracker: AppUsageTracker,
    val offlineMedia: OfflineMediaCoordinator,
    val postDownloads: PostDownloads,
    val pictureTags: PictureTags = PictureTags.None,
    val pictureLikeness: PictureLikeness = PictureLikeness.None,
    val viewerQueue: ViewerQueue = ViewerQueue(),
    val descriptionSearch: DescriptionSearch = DescriptionSearch.None,
)

data class WorkflowDependencies(
    val codexCleaning: CodexCleaningService,
    val likesCodexSync: LikesCodexSyncService,
    val codexTransfer: CodexTransferService,
    val profileBackup: ProfileBackupService,
    val autoBackup: AutoBackupWorkflow? = null,
    val profileDeletion: ProfileDeletionService,
)

interface TheoriaAppContainer {
    val data: DataDependencies
    val sources: SourceDependencies
    val updates: UpdateDependencies
    val features: FeatureDependencies
    val workflows: WorkflowDependencies

    val customSites: CustomSitesController

    val series: SeriesDependencies? get() = null

    val extensionSites: ExtensionSites? get() = null

    val pictures: AppPictures? get() = null

    val applicationScope: CoroutineScope

    suspend fun awaitSources() {}
}

interface TheoriaAppContainerOwner {
    val appContainerState: StateFlow<com.theoriacodex.data.storage.ApplicationDataState<TheoriaAppContainer>>

    fun startAppContainer()

    suspend fun awaitAppContainer(): TheoriaAppContainer

    suspend fun retryAppContainer(): TheoriaAppContainer
}

internal class DefaultTheoriaAppContainer(
    context: Context,
    private val cookieBridge: SiteCookieBridge,
    private val httpClients: AppHttpClients,
    private val hostOutages: HostOutageTracker,
    private val networkOnline: StateFlow<Boolean>,
    private val extensionHost: ExtensionSourceHost? = null,
    networkMetered: Flow<Boolean> = flowOf(false),
) : TheoriaAppContainer {
    private val appContext = context.applicationContext
    private val storageDirectory = File(appContext.filesDir, "theoria_codex")
    private val durableStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeBehind = WriteBehind(durableStoreScope)
    override val applicationScope: CoroutineScope get() = durableStoreScope

    override suspend fun awaitSources() = sourceReadiness.await()
    private val offlineStore = OfflineMediaStore(File(storageDirectory, "offline_media"))
    private val fileStoreRecoveryRegistry = FileStoreRecoveryRegistry()
    private val savedSearches = FileBackedSavedSearchRepository(
        storageDirectory, recoveryRegistry = fileStoreRecoveryRegistry, sourceName = { it.displayName() },
    )
    private val tagSuggestionStore = FileBackedTagSuggestionStore(
        storeFile = File(storageDirectory, "tag_suggestions.json"),
        seedData = loadSeedTagSuggestions(appContext),
        recoveryRegistry = fileStoreRecoveryRegistry,
        writeBehind = writeBehind,
    )
    private val siteHealthCheck = SiteHealthCheck(hostOutages, httpClients.sources)
    private val builtInAgents = SharedPreferencesBuiltInAgentStore(appContext)
    private val sourceHttpClient = DefaultSourceHttpClient(
        outages = hostOutages,
        userAgentFor = cookieBridge::userAgentFor,
        okHttpClient = httpClients.sources,
    )
    private val credentialStore = AndroidSecureSourceCredentialsStore(appContext)
    private val accountStore = ObservableSourceAccountStore(delegate = credentialStore)
    private val pixivAuthApi = PixivAuthApi(sourceHttpClient)
    private val pixivTokenCoordinator = PixivTokenCoordinator(
        credentialsProvider = accountStore,
        authApi = pixivAuthApi,
    )
    private val pixivAuthController = PixivPkceController(
        authApi = pixivAuthApi,
        credentialsProvider = accountStore,
        sessionStore = AndroidPixivPkceSessionStore(appContext),
        signInScope = durableStoreScope,
    )
    private val pixivUgoiraMetadataCache = PixivUgoiraMetadataCache()
    private val pixivUgoiraClient = PixivUgoiraClient(
        credentialsProvider = accountStore,
        httpClient = sourceHttpClient,
        tokenCoordinator = pixivTokenCoordinator,
        archiveDirectory = File(appContext.cacheDir, "ugoira"),
        offlineArchiveLookup = { id ->
            offlineStore.find(PostId(SourceKey.PIXIV, id))?.full?.localPath?.let(::File)
        },
        metadataCache = pixivUgoiraMetadataCache,
        downloadClient = httpClients.downloads,
        retiredArchiveDirectory = File(appContext.cacheDir, "theoria_codex/pixiv/ugoira"),
        outages = hostOutages,
    )
    private val allPotentialSourceRegistry = RealAdapterRegistry(
        credentialsProvider = accountStore,
        httpClient = sourceHttpClient,
        exposedSources = exposedRealSources(rule34XxxConfigured = true),
        pixivTokenCoordinator = pixivTokenCoordinator,
        pixivUgoiraMetadataCache = pixivUgoiraMetadataCache,
    )
    private val siteProfiles = DataStoreSiteProfileRepository(
        baseDirectory = storageDirectory,
        scope = durableStoreScope,
        recoveryRegistry = fileStoreRecoveryRegistry,
    )
    private val siteFamilies = SiteFamilyRegistry.default()
    private val customSourceRuntime = CustomSourceRuntime(
        profiles = siteProfiles.whenOpened(siteProfiles.observeProfiles()),
        credentials = credentialStore,
        families = siteFamilies,
        http = CustomSiteHttpClient(
            readTimeoutMs = CUSTOM_SITE_READ_TIMEOUT_MS,
            outages = hostOutages,
            okHttpClient = httpClients.sources,
        ),
        scope = durableStoreScope,
        publishMediaKeys = cookieBridge::updateMediaKeys,
    )
    private val accountsRefreshed = AtomicBoolean(false)
    private val sourceReadiness = SourceReadiness(::refreshAccountAvailability) { customSourceRuntime.awaitFirstBuild() }
    private val fileMirrors = FileMirrorIndex()
    private val listingPictures = ListingPictures(appContext, durableStoreScope, fileMirrors, limited = hostOutages::isRateLimited)
    private val sourceRegistry = CompositeSourceAdapterRegistry(
        potentialBuiltIns = allPotentialSourceRegistry,
        availableBuiltIns = accountStore.availableSources,
        custom = customSourceRuntime.snapshot,
        annotateListing = listingPictures::annotate,
    )
    private val availableSources: StateFlow<Set<SourceKey>> =
        combine(accountStore.availableSources, customSourceRuntime.snapshot) { builtIns, custom -> builtIns + custom.adapters.keys }
            .stateIn(durableStoreScope, SharingStarted.Eagerly, accountStore.availableSources.value)
    private val contentDatabase = TheoriaRoomDatabase.create(appContext)
    private val mediaDurationRepository = RoomMediaDurationRepository(contentDatabase)
    private val boundedMediaDurationProbe = BoundedMediaDurationProbe(DefaultSourceHttpClient(outages = hostOutages, okHttpClient = httpClients.video))
    private val mediaDurationAcquisitionEngine = MediaDurationAcquisitionEngine(
        registry = sourceRegistry,
        probe = boundedMediaDurationProbe,
    )
    private val mediaDurationCoordinator = MediaDurationCoordinator(
        acquirer = mediaDurationAcquisitionEngine,
        durationRepository = mediaDurationRepository,
        parentScope = durableStoreScope,
    )

    private val profileWriteGuard = ProfileLibraryWriteGuard()
    private val visualSignatures = RoomVisualSignatureRepository(contentDatabase)
    private val previewReachable: (Post) -> Boolean = { post ->
        postStillImageCandidate(post)?.let { !hostOutages.isRateLimited(it.url) } ?: true
    }
    private val libraryHashes = LibraryPictureBackfill(visualSignatures, previewReachable, listingPictures.hasher::hash)
    private val contentRepository = RoomCodexLikesRepository(
        contentDatabase, writeGuard = profileWriteGuard, snapshotScope = durableStoreScope,
        onSavedUnhashed = { post -> durableStoreScope.hashSaved(libraryHashes, post) },
    )
    private val motionReachable: (Post) -> Boolean = { post -> !hostOutages.holdsMotion(post) }
    override val pictures = appPictures(
        appContext, httpClients.shared, visualSignatures, RoomDescriptionVectorRepository(contentDatabase), libraryHashes,
        pixivUgoiraClient, offlineStore::find, { id -> sourceRegistry.adapterFor(id.source)?.resolvePost(id) }, previewReachable, motionReachable,
        { activeLibraryScope(settingsRepository, codexRepository) }, durableStoreScope,
    )
    private val codexRepository: CodexRepository = contentRepository
    private val likesRepository: LikesRepository = contentRepository
    private val codexLikesTransactions: CodexLikesTransactions = contentRepository
    private val queryRepository = FileBackedQueryRepository(
        storageDirectory,
        recoveryRegistry = fileStoreRecoveryRegistry,
    )
    private val recentsRepository = RoomRecentsRepository(contentDatabase)
    private val settingsRepository = DataStoreSettingsRepository(
        baseDirectory = storageDirectory,
        scope = durableStoreScope,
        recoveryRegistry = fileStoreRecoveryRegistry,
        profileWriteGuard = profileWriteGuard,
    )
    private val openedSettings = settingsRepository.whenOpened(settingsRepository.observeSettings())
    private val searchFirstPage = FirstPageStore(File(appContext.cacheDir, FirstPageStore.SEARCH_FILE_NAME))
    private val forYouDeck = FirstPageStore(
        File(appContext.cacheDir, FirstPageStore.FOR_YOU_FILE_NAME), maxAgeMs = FirstPageStore.FOR_YOU_MAX_AGE_MS,
    )
    private val keptShelves = KeptShelfPages.stored(appContext.cacheDir) { !profileWriteGuard.isRetired(it) }
    private val forYouLaneDials = FileBackedForYouLaneDialsRepository(
        storageDirectory, profileWriteGuard::isRetired, recoveryRegistry = fileStoreRecoveryRegistry,
    )
    private val profileDeletion = ProfileDeletionService(settingsRepository, contentRepository,
        File(storageDirectory, "pending_profile_deletion.json"), profileWriteGuard,
        removeProfileCaches = {
            forYouDeck.clear()
            keptShelves.clear()
            runCatchingPreservingCancellation { offlineMedia.removeProfile(it) }
                .onFailure { error -> Diagnostics.report("library", "A removed profile's offline copies could not be deleted", error) }
        },
        removeProfileStatistics = {
            statisticsRepository.deleteProfileStatistics(it)
            forYouLaneDials.deleteProfile(it)
        })
    private val statisticsStore = DataStoreStatisticsRepository(
        baseDirectory = storageDirectory,
        scope = durableStoreScope,
        recoveryRegistry = fileStoreRecoveryRegistry,
        writeBehind = writeBehind,
        writeGuard = profileWriteGuard,
    )
    private val statisticsRepository = com.theoriacodex.app.statistics.ThumbnailStatisticsRepository(
        delegate = statisticsStore,
        scope = durableStoreScope,
        store = com.theoriacodex.data.repository.StatisticsThumbnailStore(File(appContext.filesDir, "statistics_thumbnails")),
        snapshots = statisticsStore.whenOpened(statisticsStore.observeAllProfiles()),
        fetch = { post, destination ->
            com.theoriacodex.app.statistics.fetchStatisticsThumbnail(appContext, post, destination)
        },
    )
    private val offlineAcquisition = OfflineMediaAcquisition(appContext, sourceRegistry, settingsRepository, pixivUgoiraClient) {
            url, headers, destination ->
        appContext.videoPlaybackInfrastructure().copyFullyCached(url, headers, destination)
    }
    private val offlineMedia = OfflineMediaCoordinator(
        store = offlineStore,
        scope = durableStoreScope,
        resolve = offlineAcquisition::resolve,
        selectMedia = offlineAcquisition::selectMedia,
        acquire = offlineAcquisition::acquire,
        pendingStore = OfflinePendingJobStore(File(storageDirectory, "offline_jobs.json")),
        stillWanted = contentRepository::stillWantedOffline,
        awaitSources = sourceReadiness::await,
    )
    private val cacheRepository = OfflineAwareCacheRepository(FileBackedCacheRepository(storageDirectory, stillOf = { post -> post.stillPreview }), offlineMedia)
    private val readingPositions = FileBackedReadingPositionRepository(storageDirectory, writeBehind = writeBehind)
    private val galleryReadingModes = FileBackedGalleryReadingModeRepository(storageDirectory)
    override val series: SeriesDependencies? = extensionHost?.let { host ->
        val choices = DeviceExtensionChoices.on(appContext)
        host.bind(choices)
        val repository = RoomSeriesRepository(contentDatabase)
        val downloads = SeriesDownloads(
            store = offlineStore,
            queueFile = File(appContext.noBackupFilesDir, "series_download_queue.json"),
            repository = repository,
            source = host::source,
            covers = host.covers,
            transport = SeriesHttpTransport(httpClients.downloads, storageDirectory),
            scheduler = SeriesDownloadScheduler(appContext) { settingsRepository.observeSettings().first().cache },
            deleteAfterReading = { settingsRepository.observeSettings().first().seriesDeleteAfterReading },
            downloadQuality = { settingsRepository.observeSettings().first().cache.downloadQuality },
            metered = appContext::isMediaNetworkMetered,
        )
        SeriesDependencies(
            repository, host::sources, host::source, host.extensions, host.repos(httpClients.shared), downloads, scope = durableStoreScope, covers = host.covers,
            pictures = ChapterPictures(repository) { source, page -> (page.localPath ?: page.url)?.let { pictureHashAt(appContext, it, source, cachedOnly = true) } },
            log = { Log.i("SeriesReader", it) },
            loadedSources = host::loadedSources,
            shelves = RoomSeriesShelves(contentDatabase),
            waitsForWifi = combine(networkMetered, settingsRepository.observeSettings()) { metered, settings ->
                WaitsForWifi(user = metered && !settings.cache.downloadsOverMetered, automatic = metered)
            }.distinctUntilChanged(),
        )
    }

    private val profileBackup = ProfileBackupService(
        settings = settingsRepository,
        store = RoomProfileBackupStore(contentDatabase),
        savedSearches = savedSearches,
        readingPositions = readingPositions,
        journalFile = File(storageDirectory, "pending_profile_restore.json"),
        statistics = statisticsStore,
        writeGuard = profileWriteGuard,
        siteProfiles = siteProfiles,
        extensionRepos = series?.repos,
        extensionSources = { extensionHost?.availability() ?: SourceAvailability() },
        learnSourceNames = { names -> extensionHost?.learnSourceNames(names) },
        flushPendingWrites = writeBehind::flushAll,
        profileRemovalPending = profileDeletion::isPending,
        galleryReadingModes = galleryReadingModes,
    )
    private val autoBackup = AutoBackupWorkflow(
        store = SharedPreferencesAutoBackupStore(appContext),
        openFolder = { AndroidAutoBackupFolder(appContext.contentResolver, it.toUri()) },
        export = { profileBackup.export(includeRecents = true) },
        scope = durableStoreScope,
    )
    private val uiRestoreRepository = DataStoreUiRestoreRepository(
        baseDirectory = storageDirectory,
        scope = durableStoreScope,
        recoveryRegistry = fileStoreRecoveryRegistry,
    )
    private val appUsageTracker = AppUsageTracker(
        repository = statisticsRepository,
        scope = durableStoreScope,
        flushPendingWrites = writeBehind::flushAll,
    )
    private val updateStateStore = FileBackedUpdateStateStore(
        file = File(storageDirectory, "update_state.json"),
        recoveryRegistry = fileStoreRecoveryRegistry,
    )
    private val updater = AppUpdater(
        context = appContext,
        feedClient = GitHubReleaseFeedClient(
            owner = BuildConfig.UPDATE_REPO_OWNER,
            repo = BuildConfig.UPDATE_REPO_NAME,
            assetName = BuildConfig.UPDATE_ASSET_NAME,
            apiBaseUrl = BuildConfig.UPDATE_API_BASE_URL,
            httpClient = DefaultSourceHttpClient(maxRetries = 0, okHttpClient = httpClients.sources),
        ),
        downloadManager = ApkDownloadManager(
            context = appContext,
        ),
        validator = ApkUpdateValidator(appContext),
        stateStore = updateStateStore,
        scope = durableStoreScope,
    )

    override val data = DataDependencies(
        storageDirectory = storageDirectory,
        codexRepository = codexRepository,
        likesRepository = likesRepository,
        queryRepository = queryRepository,
        recentsRepository = recentsRepository,
        settingsRepository = settingsRepository,
        statisticsRepository = statisticsRepository,
        cacheRepository = cacheRepository,
        uiRestoreRepository = uiRestoreRepository,
        mediaDurationRepository = mediaDurationRepository,
        recoveredStores = fileStoreRecoveryRegistry.recoveries,
        readingPositions = readingPositions,
        galleryReadingModes = galleryReadingModes,
        savedSearches = savedSearches,
        fileMirrors = fileMirrors,
        forYouVerdicts = RoomForYouVerdictRepository(contentDatabase, profileWriteGuard),
        forYouLaneDials = forYouLaneDials,
        visualSignatures = visualSignatures,
        writeBehind = writeBehind,
        keptShelves = keptShelves,
        clearFirstPages = {
            searchFirstPage.clear()
            forYouDeck.clear()
            keptShelves.clear()
        },
    )

    private val postResolutions = PostResolutionFlights()

    override val sources = SourceDependencies(
        accounts = accountStore,
        pixivAuthApi = pixivAuthApi,
        pixivAuthController = pixivAuthController,
        pixivUgoiraClient = pixivUgoiraClient,
        registry = sourceRegistry,
        availableSources = availableSources,
        networkOnline = networkOnline,
        pixivTokens = pixivTokenCoordinator,
        outages = hostOutages,
        healthCheck = siteHealthCheck,
        warmConnections = { if (!appContext.isMediaNetworkMetered()) httpClients.warmRecentHosts() },
        postResolutions = postResolutions,
    )

    override val updates = UpdateDependencies(
        updater = updater,
        enabled = BuildConfig.UPDATER_ENABLED,
    )

    private val tagAffinity = shareTagAffinityInputs(
        durableStoreScope, settingsRepository, likesRepository, codexRepository, savedSearches, statisticsRepository,
        predicted = pictures.tagger.library,
    )

    private val tagCounts = TagCountCoordinator(sourceRegistry, tagSuggestionStore)

    override val features = FeatureDependencies(
        search = SearchCoordinator(
            registry = sourceRegistry,
            queryRepository = queryRepository,
            settingsRepository = settingsRepository,
            uiRestoreRepository = uiRestoreRepository,
            recentsRepository = recentsRepository,
            statisticsRepository = statisticsRepository,
            tagCounts = tagCounts,
            tagSuggestionStore = tagSuggestionStore,
            firstPageStore = searchFirstPage,
            postResolutions = postResolutions,
            fileMirrors = data.fileMirrors,
            openedSettings = statisticsStore.whenOpened(openedSettings),
        ),
        forYou = ForYouCoordinator(
            registry = sourceRegistry,
            statisticsRepository = statisticsRepository,
            tagAffinity = { profile ->
                tagAffinity.forProfile(profile).let { if (pictures.tagger.ready.value) it else it.copy(pictures = PictureEvidence()) }
            },
            tagCounts = tagCounts,
            tagSuggestionStore = tagSuggestionStore,
            postResolutions = postResolutions,
            fileMirrors = data.fileMirrors,
            deckStore = forYouDeck,
            deckWritable = { !profileWriteGuard.isRetired(it) },
        ),
        tagAffinity = tagAffinity,
        relatedPosts = RelatedPostsLoader(
            sourceRegistry,
            tagCounts,
            data.fileMirrors,
            pictures.tagger,
            postResolutions,
        ),
        comments = CommentsLoader(sourceRegistry),
        creatorProfile = CreatorProfileCoordinator(registry = sourceRegistry,
            follows = com.theoriacodex.data.repository.CreatorFollowsRepository(settingsRepository),
            postResolutions = postResolutions, fileMirrors = data.fileMirrors),
        mediaDurationCoordinator = mediaDurationCoordinator,
        appUsageTracker = appUsageTracker,
        offlineMedia = offlineMedia,
        postDownloads = appPostDownloads(appContext, File(storageDirectory, "download_jobs.json"), durableStoreScope,
            settingsRepository, sources, sourceReadiness::await),
        pictureTags = pictures.tagger,
        pictureLikeness = pictures.likeness,
        descriptionSearch = pictures.descriptionSearch,
    )

    override val workflows = WorkflowDependencies(
        codexCleaning = CodexCleaningService(codexLikesTransactions),
        likesCodexSync = LikesCodexSyncService(
            transactions = codexLikesTransactions,
            codexRepository = codexRepository,
            likes = likesRepository,
            mirrors = data.fileMirrors,
            canonicalizePost = offlineMedia::withoutOfflineLocations,
        ),
        codexTransfer = CodexTransferService(
            codexRepository = codexRepository,
            transactions = codexLikesTransactions,
            cacheRepository = cacheRepository,
            sourceRegistry = sourceRegistry,
            canonicalizePost = offlineMedia::withoutOfflineLocations,
            keepOffline = { codexId, posts -> offlineMedia.keepOffline(codexOfflineOwner(codexId), posts) },
        ),
        profileBackup = profileBackup,
        autoBackup = autoBackup,
        profileDeletion = profileDeletion,
    )

    override val extensionSites: ExtensionSites? get() = extensionHost

    private var seriesScheduling: Job? = null
    private var checksScheduling: Job? = null
    private var savedSearchMarks: Job? = null
    private var activeProfileUsage: Job? = null

    override val customSites: CustomSitesController = CustomSitesControllerImpl(
        profiles = siteProfiles,
        credentials = credentialStore,
        prober = SiteProber(siteFamilies, CustomSiteHttpClient(okHttpClient = httpClients.sources.holdingRateLimits(hostOutages))),
        runtime = customSourceRuntime.snapshot,
        settings = settingsRepository,
        openedSettings = openedSettings,
        library = contentRepository,
        scope = durableStoreScope,
        outages = hostOutages,
        cookieBridge = cookieBridge,
        builtInAgents = builtInAgents,
        clearsChallenge = { url, userAgent -> siteHealthCheck.clearsChallenge(url, mapOf("User-Agent" to userAgent)) },
        retryRateLimit = RateLimitRetry(hostOutages, httpClients.sources)::retry,
        runBuiltInSearch = { source ->
            sourceRegistry.adapterFor(source)?.let { adapter ->
                adapter.search(Query.newest(adapter.sourceKey), null)
                true
            } ?: false
        },
    )

    init {
        durableStoreScope.launch {
            siteProfiles.whenOpened(siteProfiles.observeProfiles()).map(::siteHosts).collect(cookieBridge::updateSiteHosts)
        }
    }

    suspend fun awaitDurableStores() = coroutineScope {
        appContext.deleteSharedPreferences("browser_verified_sites")
        siteProfiles.awaitReady()
        forYouLaneDials.awaitReady()
        cookieBridge.updateSiteHosts(siteHosts(siteProfiles.observeProfiles().first()))
        cookieBridge.updateBuiltInAgents(builtInAgents.read())
        val settingsReady = async { settingsRepository.awaitReady() }
        val statisticsReady = async { statisticsStore.awaitReady() }
        val uiRestoreReady = async { uiRestoreRepository.awaitReady() }
        val contentReady = async { openProfileLibrary(contentDatabase) }
        val imageKeyReady = async { extensionHost?.warmImageKey() }
        val accountsReady = async { runCatchingPreservingCancellation { refreshAccountAvailability() } }
        scheduleStartupFeedPrefetch(settingsReady, uiRestoreReady, imageKeyReady, accountsReady)
        settingsReady.await()
        statisticsReady.await()
        activeProfileUsage = activeProfileUsage
            ?: appUsageTracker.followActiveProfile(settingsRepository.observeSettings().map { it.activeProfileId }, durableStoreScope)
        uiRestoreReady.await()
        contentReady.await()
        imageKeyReady.await()
        accountsReady.await()
        data.homeTabs.restore()
        profileBackup.recoverPendingRestore()
        profileDeletion.recoverPendingDeletion()
        reclaimStrandedProfiles()
        keepSavedSearchMarksCurrent()
        claimOrphanedMainStatistics()
        offlineMedia.recoverPendingJobs()
        sourceReadiness.open()
        startSeriesScheduling()
        startBackgroundChecks()
        durableStoreScope.launch {
            runCatchingPreservingCancellation { keepLibraryPicturesScheduled(appContext, pictures) }
                .onFailure { Diagnostics.report("similarity", "The Library's picture indexing could not be scheduled", it) }
        }
        durableStoreScope.launch {
            runCatchingPreservingCancellation { pictures.tags.writeThrough() }
                .onFailure { Diagnostics.report("vision", "This session's picture tags could not be stored", it) }
        }
    }

    private suspend fun reclaimStrandedProfiles() {
        runCatchingPreservingCancellation {
            settingsRepository.reclaimStrandedProfiles(
                contentRepository.observeCodices().first(), contentRepository.likedProfileIds(),
            )
        }.onFailure { Diagnostics.report("library", "Profiles missing from settings could not be brought back", it) }
    }

    private suspend fun keepSavedSearchMarksCurrent() {
        if (savedSearchMarks != null) return
        suspend fun follow(entries: List<SavedSearchEntry>) {
            runCatchingPreservingCancellation { uiRestoreRepository.followSavedSearchQueries(entries) }
                .onFailure { Diagnostics.report("checks", "Saved search marks could not follow an edit", it) }
        }
        follow(savedSearches.observeSavedSearches().first())
        savedSearchMarks = durableStoreScope.launch { savedSearches.observeSavedSearches().collect(::follow) }
    }

    private fun startSeriesScheduling() {
        if (seriesScheduling != null) return
        seriesScheduling = series?.let { series ->
            durableStoreScope.launch {
                runCatchingPreservingCancellation { series.downloads.resume() }
                    .onFailure { Diagnostics.report("series", "Chapter downloads could not resume", it) }
            }
            durableStoreScope.launch {
                val network = settingsRepository.observeSettings().map { it.cache.downloadsOverMetered to it.cache.downloadsOverRoaming }
                runCatchingPreservingCancellation { series.downloads.rescheduleOnChanges(series.extensions.revision, network) }
                    .onFailure { Diagnostics.report("series", "Chapter downloads stopped following source and network changes", it) }
            }
            durableStoreScope.launch {
                runCatchingPreservingCancellation {
                    val waiting = series.downloads.waitingByLane(series.extensions.revision)
                    followDownloadsWaiting(appContext, waiting) { series.repository.series(it)?.series }
                }.onFailure { Diagnostics.report("series", "Waiting download notices stopped following the queue", it) }
            }
        }
    }

    private fun startBackgroundChecks() {
        if (checksScheduling != null) return
        checksScheduling = durableStoreScope.launch {
            val anySeries = series?.repository?.observeHasFollowed() ?: flowOf(false)
            val anyExtensions = series?.let { anyExtensionsToRefresh(it.repos, it.extensionChanges) } ?: flowOf(false)
            keepSeriesUpdatesScheduled(
                appContext,
                anythingToCheck(anySeries, settingsRepository.observeSettings(), savedSearches.observeSavedSearches(), anyExtensions),
                settingsRepository.observeSettings(),
            )
        }
        durableStoreScope.launch {
            runCatchingPreservingCancellation {
                observeUnitIds().collect { data.unitAlerts.sync(System.currentTimeMillis()) { currentUnitIds() } }
            }.onFailure { Diagnostics.report("checks", "Unit alerts stopped following the followed items", it) }
        }
    }

    private suspend fun refreshAccountAvailability() {
        if (accountsRefreshed.get()) return
        accountStore.refreshAvailability()
        accountsRefreshed.set(true)
    }

    private fun scheduleStartupFeedPrefetch(
        settingsReady: Deferred<Unit>,
        uiRestoreReady: Deferred<Unit>,
        imageKeyReady: Deferred<Unit?>,
        accountsReady: Deferred<Result<Unit>>,
    ) {
        val app = appContext as? TheoriaApplication ?: return
        app.startupFeedPrefetch.schedule(durableStoreScope) {
            uiRestoreReady.await()
            prefetchStartupFeedVideos(
                appContext = appContext,
                queryRepository = queryRepository,
                uiRestoreRepository = uiRestoreRepository,
                settingsRepository = settingsRepository,
                searchFirstPage = searchFirstPage,
                availableSources = {
                    settingsReady.await()
                    imageKeyReady.await()
                    if (accountsReady.await().isFailure) sourceReadiness.await() else customSourceRuntime.awaitFirstBuild()
                    sourceRegistry.availableSources()
                },
                readingPositions = readingPositions,
                recents = recentsRepository,
            )
        }
    }

    private suspend fun claimOrphanedMainStatistics() {
        val liveProfiles = settingsRepository.observeSettings().first().recommendationProfiles
        val primary = liveProfiles.firstOrNull() ?: return
        statisticsRepository.claimOrphanedMainLegacyStatistics(
            primaryProfileId = primary.profileId,
            existingProfileIds = liveProfiles.mapTo(HashSet()) { it.profileId },
        )
    }
}

private fun siteHosts(profiles: List<SiteProfile>): Set<String> = profiles.mapTo(HashSet()) { it.address.host }

private const val CUSTOM_SITE_READ_TIMEOUT_MS = 20_000
