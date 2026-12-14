package com.theoriacodex.app.settings

import com.theoriacodex.app.sourceauth.CredentialStoreRecoveryState
import com.theoriacodex.app.sourceauth.CredentialStoreUnavailableException
import com.theoriacodex.app.statistics.AppUsageTracker
import com.theoriacodex.data.repository.InMemoryCacheRepository
import com.theoriacodex.data.repository.InMemoryCodexRepository
import com.theoriacodex.data.repository.InMemoryLikesRepository
import com.theoriacodex.data.repository.InMemorySettingsRepository
import com.theoriacodex.data.repository.InMemoryStatisticsRepository
import com.theoriacodex.data.repository.InMemoryUiRestoreRepository
import com.theoriacodex.data.storage.CorruptionRecovery
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.sources.credentials.UserApiKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

fun kotlinx.coroutines.test.TestScope.settingsOwner(
    settingsRepository: com.theoriacodex.data.repository.SettingsRepository = InMemorySettingsRepository(),
    uiRestoreRepository: com.theoriacodex.data.repository.UiRestoreRepository = InMemoryUiRestoreRepository(),
    accounts: FakeSettingsAccountGateway = FakeSettingsAccountGateway(),
    recoveredStores: StateFlow<List<CorruptionRecovery>> = MutableStateFlow(emptyList()),
    availableSources: StateFlow<Set<SourceKey>> = MutableStateFlow(setOf(SourceKey.PIXIV)),
    likesRepository: com.theoriacodex.data.repository.LikesRepository = InMemoryLikesRepository(),
    codexRepository: com.theoriacodex.data.repository.CodexRepository = InMemoryCodexRepository(),
    profileMutations: SettingsProfileMutations? = null,
): SettingsViewModel {
    val statisticsRepository = InMemoryStatisticsRepository()
    return SettingsViewModel(
        dependencies = SettingsOwnerDependencies(
            settingsRepository = settingsRepository,
            cacheRepository = InMemoryCacheRepository(),
            uiRestoreRepository = uiRestoreRepository,
            likesRepository = likesRepository,
            codexRepository = codexRepository,
            statisticsRepository = statisticsRepository,
            appUsageTracker = AppUsageTracker(
                repository = statisticsRepository,
                scope = backgroundScope,
                elapsedRealtime = { 0L },
                tickIntervalMs = 0L,
            ),
            profileMutations = profileMutations ?: object : SettingsProfileMutations {
                override suspend fun removeProfile(profileId: String) { settingsRepository.removeRecommendationProfile(profileId) }
            },
            accounts = accounts,
            availableSources = availableSources,
            recoveredStores = recoveredStores,
        ),
        coroutineScope = backgroundScope,
    )
}

class FakeSettingsAccountGateway(
    gelbooru: UserApiKey? = null,
    rule34Xxx: UserApiKey? = null,
) : SettingsAccountGateway {
    private val mutableRecovery = MutableStateFlow<CredentialStoreRecoveryState>(
        CredentialStoreRecoveryState.Ready,
    )
    override val recoveryState: StateFlow<CredentialStoreRecoveryState> = mutableRecovery
    private var gelbooruCredential = gelbooru
    private var rule34XxxCredential = rule34Xxx
    var savedGelbooru: UserApiKey? = null
    var gelbooruSaveCount = 0
    var failGelbooruSaveWithRecovery: CredentialStoreRecoveryState? = null
    var pixivConnected = false
    var heldSnapshot: CompletableDeferred<Unit>? = null

    override suspend fun loadSnapshot(): SettingsAccountSnapshot {
        if (mutableRecovery.value != CredentialStoreRecoveryState.Ready) {
            throw CredentialStoreUnavailableException()
        }
        val snapshot = SettingsAccountSnapshot(
            pixivStatusLabel = if (pixivConnected) "Connected" else "Not connected",
            pixivConnected = pixivConnected,
            gelbooruUserId = gelbooruCredential?.userId.orEmpty(),
            gelbooruConfigured = gelbooruCredential != null,
            rule34XxxUserId = rule34XxxCredential?.userId.orEmpty(),
            rule34XxxConfigured = rule34XxxCredential != null,
        )
        heldSnapshot?.await()
        return snapshot
    }

    override suspend fun startPixivAuthorization(): String = "https://example.test/pixiv"
    override suspend fun disconnectPixiv() = Unit
    override suspend fun currentApiKey(source: SourceKey): String? = when (source) {
        SourceKey.GELBOORU -> gelbooruCredential?.apiKey
        SourceKey.RULE34XXX -> rule34XxxCredential?.apiKey
        else -> null
    }
    override suspend fun saveUserApiKey(source: SourceKey, key: UserApiKey) {
        if (source == SourceKey.RULE34XXX) {
            rule34XxxCredential = key
            return
        }
        gelbooruSaveCount += 1
        failGelbooruSaveWithRecovery?.let { recovery ->
            mutableRecovery.value = recovery
            throw CredentialStoreUnavailableException()
        }
        savedGelbooru = key
        gelbooruCredential = key
    }
    override suspend fun clearUserApiKey(source: SourceKey) {
        if (source == SourceKey.RULE34XXX) rule34XxxCredential = null else gelbooruCredential = null
    }
    override suspend fun resetAfterReconnectRequired(): Boolean {
        mutableRecovery.value = CredentialStoreRecoveryState.Ready
        gelbooruCredential = null
        rule34XxxCredential = null
        return true
    }
}
