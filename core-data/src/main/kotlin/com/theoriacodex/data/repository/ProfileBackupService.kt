package com.theoriacodex.data.repository

import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.data.storage.AtomicJsonFileStore
import com.theoriacodex.data.storage.deleteOrphanedTempFilesOnce
import com.theoriacodex.data.storage.deleteRegularFiles
import java.io.File
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.ExtensionRepo
import com.theoriacodex.domain.series.ExtensionRepoList
import com.theoriacodex.domain.series.SourceAvailability
import com.theoriacodex.domain.source.SiteProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

class ProfileRestorePendingException(cause: Throwable) : IllegalStateException(
    "Restore paused. Reopen Theoria to finish safely. Your existing profiles are preserved.", cause,
)

class ProfileBackupService(
    private val settings: SettingsRepository,
    private val store: ProfileBackupStore,
    private val savedSearches: SavedSearchRepository,
    private val readingPositions: ReadingPositionRepository,
    private val journalFile: File,
    private val statistics: StatisticsRepository? = null,
    private val writeGuard: ProfileLibraryWriteGuard? = null,
    private val codec: ProfileBackupCodec = ProfileBackupCodec(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val siteProfiles: SiteProfileRepository = InMemorySiteProfileRepository(),
    private val extensionRepos: ExtensionRepoList? = null,
    private val extensionSources: suspend () -> SourceAvailability = { SourceAvailability() },
    private val learnSourceNames: suspend (Map<SourceKey, String>) -> Unit = {},
    private val flushPendingWrites: suspend () -> Unit = {},
    private val profileRemovalPending: () -> Boolean = { false },
    private val galleryReadingModes: GalleryReadingModeRepository = InMemoryGalleryReadingModeRepository(),
) {
    private val mutex = Mutex()
    private val journalStore = AtomicJsonFileStore()

    suspend fun export(includeRecents: Boolean = true): ByteArray = withContext(Dispatchers.IO) {
        mutex.withLock {
            check(!journalFile.exists()) { "Finish the pending restore before making a backup" }
            val repos = extensionRepos?.repos().orEmpty()
            flushPendingWrites()
            repeat(3) {
                val initialSettings = settings.observeSettings().first()
                val sites = siteProfiles.observeProfiles().first()
                val pins = savedSearches.observeSavedSearches().first()
                val positions = if (includeRecents) readingPositions.snapshot() else emptyList()
                val allStatistics = statisticsFor(includeRecents)
                val galleries = galleryReadingModes.choices()
                val library = store.snapshot(includeRecents)
                if (initialSettings == settings.observeSettings().first() &&
                    sites == siteProfiles.observeProfiles().first() &&
                    pins == savedSearches.observeSavedSearches().first() &&
                    allStatistics == statisticsFor(includeRecents) &&
                    galleries == galleryReadingModes.choices() &&
                    (!includeRecents || positions == readingPositions.snapshot())
                ) {
                    return@withLock codec.encode(
                        profileBackupOf(clock(), initialSettings, library, pins, positions, sites, repos, allStatistics)
                            .copy(galleryReadingModes = galleries),
                    )
                }
            }
            error("Your library changed while preparing the backup. Try again after current saves finish.")
        }
    }

    private suspend fun statisticsFor(includeRecents: Boolean): Map<String, ProfileStatisticsSnapshot>? =
        if (includeRecents) statistics?.observeAllProfiles()?.first() else null

    suspend fun preview(bytes: ByteArray): BackupPreview {
        if (!isTachiyomiBackup(bytes)) {
            val backup = codec.decode(bytes)
            return BackupPreview.Profiles(backup.preview(newRepos(backup.extensionRepos)))
        }
        val backup = decodeTachiyomiBackup(bytes, clock())
        return backup.preview(runCatchingPreservingCancellation { extensionSources() }.getOrDefault(SourceAvailability()), newRepos(backup.repos))
    }

    private suspend fun newRepos(listed: List<ExtensionRepo>): List<ExtensionRepo> = extensionRepos?.let { repos ->
        runCatchingPreservingCancellation { listed.notIn(repos.repos()) }.getOrNull()
    }.orEmpty()

    suspend fun importSeries(bytes: ByteArray): SeriesImportResult = withContext(Dispatchers.IO) {
        val backup = mutex.withLock {
            check(!journalFile.exists()) { "Finish the pending restore first" }
            decodeTachiyomiBackup(bytes, clock()).also {
                store.merge(BackupLibrary(emptyList(), emptyList(), emptyList(), emptyList(), series = it.series, shelves = it.shelves))
            }
        }
        runCatchingPreservingCancellation { learnSourceNames(backup.sourceNames) }
            .onFailure { Diagnostics.report("series", "Source names from an imported backup could not be kept", it) }
        val imported = backup.importPreview()
        val repos = extensionRepos?.takeIf { backup.repos.isNotEmpty() } ?: return@withContext SeriesImportResult(imported)
        val added = runCatchingPreservingCancellation { repos.restoreFromBackup(backup.repos) }
            .getOrElse { BackupReposAdded(problems = backup.repos.associate { it.url to "Import the backup again to retry" }) }
        SeriesImportResult(imported, reposAdded = added.added, repoProblems = added.problems)
    }

    suspend fun restore(
        bytes: ByteArray,
        applyPreferences: Boolean = false,
        selectImportedProfile: Boolean = false,
    ): ProfileRestoreResult =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val backup = codec.decode(bytes)
                if (journalFile.exists()) {
                    val pending = readJournal()
                    require(codec.encode(pending.backup).contentEquals(codec.encode(backup)) &&
                        pending.applyPreferences == applyPreferences &&
                        pending.selectImportedProfile == selectImportedProfile) { "Finish the pending restore first" }
                    return@withLock finish(pending)
                }
                check(!profileRemovalPending()) { "Reopen Theoria to finish removing a profile, then restore again" }
                val pending = PendingRestore(applyPreferences, backup, selectImportedProfile)
                preflight(backup, applyPreferences)
                preflightSites(backup)
                withContext(NonCancellable) {
                    writeJournal(pending)
                    finish(pending)
                }
            }
        }

    suspend fun recoverPendingRestore(): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            deleteOrphanedTempFilesOnce(journalFile)
            deleteRegularFiles(journalFile.absoluteFile.parentFile, LEGACY_JOURNAL_TEMP_FILE)
            if (!journalFile.exists()) return@withLock false
            finish(readJournal())
            true
        }
    }

    private suspend fun preflight(imported: ProfileBackup, applyPreferences: Boolean) {
        settings.observeSettings().first().mergeRestoredSettings(imported.settings, applyPreferences).requireSettingsCapacity().also {
            require(it.followedCreators.size <= MAX_FOLLOWED_CREATORS) { "Restore would exceed the followed-creator limit" }
        }
        require(savedSearches.merged(imported.savedSearches).size <= MAX_SAVED_SEARCHES) {
            "Restore would exceed the $MAX_SAVED_SEARCHES pinned-search limit. Remove some pins first."
        }
    }

    private suspend fun preflightSites(imported: ProfileBackup) {
        val existing = siteProfiles.observeProfiles().first().mapTo(mutableSetOf(), SiteProfile::sourceId)
        val added = imported.customSources.map(SiteProfile::sourceId).filterNot(existing::contains)
        require(added.isEmpty() || existing.size + added.size <= SiteProfile.MAX_CUSTOM_SITES) {
            "Restore would exceed the ${SiteProfile.MAX_CUSTOM_SITES}-site limit. Remove some sites first."
        }
    }

    private suspend fun finish(pending: PendingRestore): ProfileRestoreResult = withContext(NonCancellable) {
        runCatchingExceptionsPreservingCancellation {
            val imported = pending.backup
            val existingProfileIds = settings.observeSettings().first().recommendationProfiles.mapTo(mutableSetOf()) { it.profileId }
            val collectionsAdded = store.merge(imported.library)
            savedSearches.merge(pinsThatFit(imported.savedSearches))
            readingPositions.merge(imported.readingPositions)
            galleryReadingModes.merge(imported.galleryReadingModes)
            val sites = siteProfiles.mergeRestored(imported.customSources)
            when {
                imported.profileStatistics != null -> statistics?.mergeRestored(imported.profileStatistics)
                imported.statistics != null -> statistics?.mergeRestoredLegacy(
                    imported.statistics,
                    imported.settings.recommendationProfiles.mapTo(linkedSetOf()) { it.profileId },
                )
            }
            val repos = extensionRepos?.takeIf { imported.extensionRepos.isNotEmpty() }?.restoreFromBackup(imported.extensionRepos)
            settings.updateSettings {
                val merged = it.mergeRestoredSettings(imported.settings, pending.applyPreferences).withinSettingsCapacity()
                if (pending.selectImportedProfile) merged.copy(activeProfileId = imported.settings.activeProfileId) else merged
            }
            val persistedIds = settings.observeSettings().first().recommendationProfiles.mapTo(mutableSetOf()) { it.profileId }
            check(imported.settings.recommendationProfiles.all { it.profileId in persistedIds } || persistedIds.size >= MAX_PERSISTED_RECOMMENDATION_PROFILES) {
                "Restored profiles were not retained"
            }
            imported.settings.recommendationProfiles.forEach { writeGuard?.reinstate(it.profileId) }
            check(journalFile.delete() || !journalFile.exists()) { "Could not finish the restore journal" }
            ProfileRestoreResult(
                profilesAdded = imported.settings.recommendationProfiles.count { it.profileId !in existingProfileIds },
                collectionsAdded = collectionsAdded,
                keptExistingSites = sites.keptExisting,
                reposAdded = repos?.added ?: 0,
                repoProblems = repos?.problems.orEmpty(),
            )
        }.getOrElse { failure ->
            throw ProfileRestorePendingException(failure)
        }
    }

    private suspend fun pinsThatFit(imported: List<SavedSearchEntry>): List<SavedSearchEntry> =
        (imported.size downTo 0).firstNotNullOf { kept -> imported.take(kept).takeIf { savedSearches.merged(it).size <= MAX_SAVED_SEARCHES } }

    private suspend fun writeJournal(pending: PendingRestore) {
        val record = buildJsonObject {
            put("applyPreferences", pending.applyPreferences)
            put("selectImportedProfile", pending.selectImportedProfile)
            put("backup", codec.encodeDocument(pending.backup))
        }
        journalStore.writeIntent(journalFile, record, JsonObject.serializer(), MAX_JOURNAL_BYTES)
    }

    private fun readJournal(): PendingRestore {
        require(journalFile.length() <= MAX_JOURNAL_BYTES) { "Restore journal is too large" }
        val raw = journalFile.readBytes().decodeToString(throwOnInvalidSequence = true)
        checkDocumentDepth(raw)
        val record = parseBackupObject(raw)
        require("operationId" !in record) { "This restore was started by version 1.2 or older and can no longer be finished" }
        val preferences = requireNotNull(record["applyPreferences"])
        require(preferences.isBackupBoolean())
        val backup = codec.decodeDocument(record.backupObject("backup"))
        val selection = record["selectImportedProfile"]
        require(selection == null || selection.isBackupBoolean())
        return PendingRestore(preferences.isTrue(), backup, selection?.isTrue() ?: false)
    }
}

internal fun profileBackupOf(
    createdAtEpochMs: Long,
    settings: AppSettings,
    library: BackupLibrary,
    savedSearches: List<SavedSearchEntry>,
    readingPositions: List<ReadingPosition>,
    customSources: List<SiteProfile>,
    extensionRepos: List<ExtensionRepo>,
    statistics: Map<String, ProfileStatisticsSnapshot>?,
): ProfileBackup {
    val profileIds = settings.recommendationProfiles.mapTo(hashSetOf()) { it.profileId }
    return ProfileBackup(createdAtEpochMs, settings, library, savedSearches, readingPositions,
        customSources = customSources, extensionRepos = extensionRepos,
        profileStatistics = statistics?.filterKeys(profileIds::contains)?.takeIf { it.isNotEmpty() })
}

private fun AppSettings.mergeRestoredSettings(imported: AppSettings, applyPreferences: Boolean): AppSettings {
    val existingProfileIds = recommendationProfiles.mapTo(mutableSetOf()) { it.profileId }
    val follows = (followedCreators + imported.followedCreators).distinctBy { it.creator.followKey() }
    val preferences = if (applyPreferences) imported else this
    return copy(
        oldSearchBar = preferences.oldSearchBar,
        seriesUpdateInterval = preferences.seriesUpdateInterval,
        checkUpdatesOnWifiOnly = preferences.checkUpdatesOnWifiOnly,
        seriesDeleteAfterReading = preferences.seriesDeleteAfterReading,
        codexLibrarySort = preferences.codexLibrarySort,
        runtime = preferences.runtime,
        cache = preferences.cache,
        contentFilters = preferences.contentFilters,
        viewer = preferences.viewer,
        recommendationProfiles = recommendationProfiles + imported.recommendationProfiles.filterNot {
            it.profileId in existingProfileIds
        },
        favoriteTagsByProfile = favoriteTagsByProfile.unionByProfile(imported.favoriteTagsByProfile),
        forYouBlacklistByProfile = forYouBlacklistByProfile.unionByProfile(imported.forYouBlacklistByProfile),
        hiddenCreatorsByProfile = hiddenCreatorsByProfile.unionByProfile(imported.hiddenCreatorsByProfile, CreatorProfile::identityKey),
        followedCreators = follows,
        creatorAliases = normalizeCreatorAliases(creatorAliases + imported.creatorAliases),
    )
}

private fun <T> Map<String, List<T>>.unionByProfile(imported: Map<String, List<T>>, key: (T) -> Any? = { it }): Map<String, List<T>> =
    (keys + imported.keys).associateWith { profileId ->
        (this[profileId].orEmpty() + imported[profileId].orEmpty()).distinctBy(key)
    }

private const val MAX_JOURNAL_BYTES = PROFILE_BACKUP_MAX_BYTES + 4_096

private val LEGACY_JOURNAL_TEMP_FILE = Regex("restore--?\\d+\\.tmp")

private fun JsonElement.isTrue() = jsonPrimitive.boolean

private data class PendingRestore(
    val applyPreferences: Boolean,
    val backup: ProfileBackup,
    val selectImportedProfile: Boolean = false,
)
