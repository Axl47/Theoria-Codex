package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.AsynchronousStore
import com.theoriacodex.data.storage.FileStoreRecoveryRegistry
import com.theoriacodex.data.storage.JsonDataStore
import com.theoriacodex.data.storage.openDecodedJsonDataStore
import com.theoriacodex.data.storage.StateCell
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.serialization.serializer

class DataStoreSettingsRepository private constructor(
    store: JsonDataStore<AppSettings>,
    profileWriteGuard: ProfileLibraryWriteGuard,
) : SettingsRepository by CellSettingsRepository(store, profileWriteGuard), AsynchronousStore by store {
    constructor(
        baseDirectory: File,
        scope: CoroutineScope,
        recoveryRegistry: FileStoreRecoveryRegistry = FileStoreRecoveryRegistry(),
        profileWriteGuard: ProfileLibraryWriteGuard = ProfileLibraryWriteGuard(),
    ) : this(
        openDecodedJsonDataStore(
            file = baseDirectory.resolve(DATASTORE_SETTINGS_FILE_NAME),
            logicalStore = "Settings",
            schemaVersion = SETTINGS_DATASTORE_SCHEMA_VERSION,
            defaultValue = SettingsDataStoreFile(),
            serializer = serializer<SettingsDataStoreFile>(),
            scope = scope,
            validate = SettingsDataStoreFile::validate,
            recoveries = recoveryRegistry,
            decode = SettingsDataStoreFile::toDomain,
            encode = SettingsDataStoreFile::fromDomain,
        ),
        profileWriteGuard,
    )
}

internal class CellSettingsRepository(
    private val cell: StateCell<AppSettings>,
    private val profileWriteGuard: ProfileLibraryWriteGuard = ProfileLibraryWriteGuard(),
) : SettingsRepository {
    override fun observeSettings(): Flow<AppSettings> = cell.data.distinctUntilChanged()

    override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
        mutateSettings { current ->
            RepositoryPolicies.Result(state = transform(current), value = Unit)
        }
    }

    override suspend fun setEnabledSources(enabledSources: Set<SourceKey>) {
        updateSettings { current ->
            current.copy(runtime = SourceWeightSettings.selectSources(current.runtime, enabledSources))
        }
    }

    override suspend fun setCacheFullImageOnSave(enabled: Boolean) {
        updateSettings { current ->
            current.copy(cache = current.cache.copy(cacheFullImageOnSave = enabled))
        }
    }

    override suspend fun setResolveUnknownAnimatedDurations(enabled: Boolean) {
        updateSettings { current ->
            current.copy(
                contentFilters = current.contentFilters.copy(resolveUnknownAnimatedDurations = enabled),
            )
        }
    }

    override suspend fun setInvertMultiImageScrollDirection(enabled: Boolean) {
        updateSettings { current ->
            current.copy(
                viewer = current.viewer.copy(invertMultiImageScrollDirection = enabled),
            )
        }
    }


    override suspend fun setActiveProfile(profileId: String) {
        updateSettings { current ->
            profileWriteGuard.requireProfileWritable(profileId)
            current.copy(activeProfileId = profileId)
        }
    }

    override suspend fun addRecommendationProfile(name: String): RecommendationProfile {
        val profileId = UUID.randomUUID().toString()
        return mutateSettings { current ->
            RepositoryPolicies.addRecommendationProfile(current, name, profileId)
        }
    }

    override suspend fun renameRecommendationProfile(profileId: String, name: String): Boolean {
        return mutateSettings { current ->
            profileWriteGuard.requireProfileWritable(profileId)
            RepositoryPolicies.renameRecommendationProfile(current, profileId, name)
        }
    }

    override suspend fun removeRecommendationProfile(profileId: String): Boolean {
        return mutateSettings { current ->
            RepositoryPolicies.removeRecommendationProfile(current, profileId)
        }
    }

    override suspend fun addForYouBlacklistEntry(
        profileId: String,
        source: SourceKey,
        tags: List<String>,
    ): Boolean {
        return mutateSettings { current ->
            profileWriteGuard.requireProfileWritable(profileId)
            RepositoryPolicies.addBlacklistEntry(current, profileId, source, tags)
        }
    }

    override suspend fun removeForYouBlacklistEntry(
        profileId: String,
        source: SourceKey,
        tags: List<String>,
    ): Boolean {
        return mutateSettings { current ->
            profileWriteGuard.requireProfileWritable(profileId)
            RepositoryPolicies.removeBlacklistEntry(current, profileId, source, tags)
        }
    }

    override suspend fun hideCreators(profileId: String, creators: List<CreatorProfile>): Boolean {
        return mutateSettings { current ->
            profileWriteGuard.requireProfileWritable(profileId)
            RepositoryPolicies.hideCreators(current, profileId, creators)
        }
    }

    override suspend fun unhideCreators(profileId: String, creators: List<CreatorProfile>): Boolean {
        return mutateSettings { current ->
            profileWriteGuard.requireProfileWritable(profileId)
            RepositoryPolicies.unhideCreators(current, profileId, creators)
        }
    }

    override suspend fun addFavoriteTag(profileId: String, source: SourceKey, tags: List<String>, name: String?): Boolean {
        return mutateSettings { current ->
            profileWriteGuard.requireProfileWritable(profileId)
            RepositoryPolicies.addFavoriteTag(current, profileId, source, tags, name)
        }
    }

    override suspend fun removeFavoriteTag(profileId: String, source: SourceKey, tags: List<String>): Boolean {
        return mutateSettings { current ->
            profileWriteGuard.requireProfileWritable(profileId)
            RepositoryPolicies.removeFavoriteTag(current, profileId, source, tags)
        }
    }

    override suspend fun renameFavoriteTag(profileId: String, source: SourceKey, tags: List<String>, name: String?): Boolean {
        return mutateSettings { current ->
            profileWriteGuard.requireProfileWritable(profileId)
            RepositoryPolicies.renameFavoriteTag(current, profileId, source, tags, name)
        }
    }

    private suspend fun <T> mutateSettings(
        policy: (AppSettings) -> RepositoryPolicies.Result<AppSettings, T>,
    ): T = cell.updateReturning { current ->
        val result = policy(current)
        val admitted = RepositoryPolicies.normalizeSettings(result.state).requireSettingsCapacity()
        normalizeDataStoreSettings(admitted) to result.value
    }
}

class DataStoreUiRestoreRepository private constructor(
    store: JsonDataStore<PersistedUiRestoreState>,
) : UiRestoreRepository by CellUiRestoreRepository(store), AsynchronousStore by store {
    constructor(
        baseDirectory: File,
        scope: CoroutineScope,
        recoveryRegistry: FileStoreRecoveryRegistry = FileStoreRecoveryRegistry(),
    ) : this(
        openDecodedJsonDataStore(
            file = baseDirectory.resolve(DATASTORE_UI_RESTORE_FILE_NAME),
            logicalStore = "Last screen",
            schemaVersion = UI_RESTORE_DATASTORE_SCHEMA_VERSION,
            defaultValue = UiRestoreDataStoreFile(),
            serializer = serializer<UiRestoreDataStoreFile>(),
            scope = scope,
            validate = UiRestoreDataStoreFile::validate,
            recoveries = recoveryRegistry,
            decode = UiRestoreDataStoreFile::toMemoryState,
            encode = UiRestoreDataStoreFile::fromMemoryState,
        ),
    )
}
