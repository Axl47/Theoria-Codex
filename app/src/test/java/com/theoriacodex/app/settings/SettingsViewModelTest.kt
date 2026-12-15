package com.theoriacodex.app.settings

import com.theoriacodex.app.statistics.StatsShareFile
import com.theoriacodex.app.statistics.WrappedRecap
import com.theoriacodex.data.repository.SettingChoices
import com.theoriacodex.data.repository.SettingToggles
import com.theoriacodex.domain.model.VideoQuality
import com.theoriacodex.app.codex.profileScopedCodexId
import com.theoriacodex.app.sourceauth.CredentialStoreRecoveryState
import com.theoriacodex.data.repository.CodexRepository
import com.theoriacodex.data.repository.InMemoryCodexRepository
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.data.repository.InMemorySettingsRepository
import com.theoriacodex.data.repository.InMemoryUiRestoreRepository
import com.theoriacodex.data.storage.CorruptionRecovery
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.sources.credentials.UserApiKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    @Test
    fun `library statistics are read only while a statistics surface subscribes`() = runTest {
        val library = InMemoryCodexRepository()
        var librarySubscriptions = 0
        val counted = object : CodexRepository by library {
            override fun observeLibraryPosts(codexIds: Set<String>) =
                library.observeLibraryPosts(codexIds).onStart { librarySubscriptions++ }
        }
        val codex = library.ensureCodex(profileScopedCodexId("profile-main", "saved"), "Saved here")
        val owner = settingsOwner(codexRepository = counted)
        runCurrent()
        library.addItem(codex.codexId, ownerPost("first"))
        runCurrent()
        assertEquals(0, librarySubscriptions)

        assertEquals(1L, owner.statistics.first { it.savedPostCount == 1L }.savedPostCount)
        assertEquals(1, librarySubscriptions)
    }

    @Test
    fun `opening Sites from elsewhere selects the page and navigates to Settings`() = runTest {
        val owner = settingsOwner()
        runCurrent()

        owner.onAction(SettingsAction.OpenCustomSites)
        runCurrent()

        assertEquals(SettingsPage.SITES, owner.state.value.page)
        assertEquals(SettingsEffect.NavigateToSettings, owner.effects.first())
    }

    @Test
    fun `a choice sheet opens only over its own page`() = runTest {
        val owner = settingsOwner()
        runCurrent()

        owner.onAction(SettingsAction.OpenPage(SettingsPage.HOME, SettingsSheet.SERIES_UPDATES))
        assertEquals(SettingsSheet.SERIES_UPDATES, owner.state.value.sheet)
        owner.onAction(SettingsAction.OpenPage(SettingsPage.STORAGE))
        assertNull(owner.state.value.sheet)
        owner.onAction(SettingsAction.OpenPage(SettingsPage.STATS, SettingsSheet.SERIES_UPDATES))
        assertNull(owner.state.value.sheet)
    }

    @Test
    fun `stats actions return to their origin on Back or cancellation`() = runTest {
        val owner = settingsOwner()
        runCurrent()
        fun open(page: SettingsPage, fromStats: Boolean = false) = owner.onAction(SettingsAction.OpenPage(page, fromStats = fromStats))
        open(SettingsPage.STATS)
        open(SettingsPage.STATS_SHARE, fromStats = true)
        open(SettingsPage.HOME)
        assertEquals(SettingsPage.STATS, owner.state.value.page)
        open(SettingsPage.STATS_COMPARE, fromStats = true)
        open(SettingsPage.HOME)
        assertEquals(SettingsPage.STATS, owner.state.value.page)
        open(SettingsPage.STATS_COMPARE, fromStats = true)
        owner.onAction(SettingsAction.SetStatsComparison(StatsShareFile()))
        owner.onAction(SettingsAction.SetStatsComparison(null))
        assertEquals(SettingsPage.STATS, owner.state.value.page)
        open(SettingsPage.STATS_SHARE)
        open(SettingsPage.HOME)
        assertEquals(SettingsPage.HOME, owner.state.value.page)
    }

    @Test
    fun `a year share is scoped only while its share page is open`() = runTest {
        val owner = settingsOwner()
        runCurrent()

        owner.onAction(SettingsAction.OpenPage(SettingsPage.STATS_SHARE, statsShareYear = 2026))
        assertEquals(2026, owner.state.value.statsShareYear)
        owner.onAction(SettingsAction.OpenPage(SettingsPage.STATS))
        assertNull(owner.state.value.statsShareYear)
        owner.onAction(SettingsAction.OpenPage(SettingsPage.STATS, statsShareYear = 2025))
        assertNull(owner.state.value.statsShareYear)
    }

    @Test
    fun `a Wrapped deck survives a share or compare handoff and Back returns to it on Stats`() = runTest {
        val owner = settingsOwner()
        runCurrent()
        val recap = WrappedRecap(owner.state.value.activeProfile.profileId, "Main", 2026, emptyList())
        val kept = OpenWrappedRecap(recap, page = 4)
        owner.onAction(SettingsAction.OpenPage(SettingsPage.STATS))
        owner.onAction(SettingsAction.SetOpenWrapped(recap))
        owner.onAction(SettingsAction.SetWrappedPage(4))

        owner.onAction(SettingsAction.OpenPage(SettingsPage.STATS_SHARE, statsShareYear = 2026, fromStats = true))
        assertEquals(2026, owner.state.value.statsShareYear)
        owner.onAction(SettingsAction.OpenPage(SettingsPage.HOME))
        assertEquals(SettingsPage.STATS, owner.state.value.page)
        assertNull(owner.state.value.statsShareYear)
        assertEquals(kept, owner.state.value.openWrapped)

        owner.onAction(SettingsAction.OpenPage(SettingsPage.STATS_COMPARE, fromStats = true))
        owner.onAction(SettingsAction.SetStatsComparison(StatsShareFile(year = 2026)))
        assertEquals(SettingsPage.STATS_COMPARE, owner.state.value.page)
        owner.onAction(SettingsAction.SetStatsComparison(null))
        assertEquals(SettingsPage.STATS, owner.state.value.page)
        assertEquals(kept, owner.state.value.openWrapped)

        owner.onAction(SettingsAction.OpenPage(SettingsPage.HOME))
        assertEquals(SettingsPage.HOME, owner.state.value.page)
        assertNull(owner.state.value.openWrapped)
    }

    @Test
    fun `switching profiles closes an open Wrapped deck and ignores a late one for the old profile`() = runTest {
        val settingsRepository = InMemorySettingsRepository()
        val owner = settingsOwner(settingsRepository = settingsRepository)
        settingsRepository.addRecommendationProfile("Other")
        runCurrent()
        val main = owner.state.value.activeProfile.profileId
        val other = owner.state.value.settings.recommendationProfiles.first { it.profileId != main }
        owner.onAction(SettingsAction.OpenPage(SettingsPage.STATS))
        owner.onAction(SettingsAction.SetOpenWrapped(WrappedRecap(main, "Main", 2026, emptyList())))
        assertEquals(main, owner.state.value.openWrapped?.recap?.profileId)

        owner.onAction(SettingsAction.SetActiveProfile(other.profileId))
        runCurrent()
        assertNull(owner.state.value.openWrapped)
        owner.onAction(SettingsAction.SetOpenWrapped(WrappedRecap(main, "Main", 2026, emptyList())))
        assertNull(owner.state.value.openWrapped)
    }

    @Test
    fun `preference actions mutate repositories and return through owner state`() = runTest {
        val settingsRepository = InMemorySettingsRepository()
        val owner = settingsOwner(settingsRepository = settingsRepository)
        runCurrent()

        owner.onAction(SettingsAction.SetToggle(SettingToggles.KeepMediaOffline, true))
        owner.onAction(SettingsAction.SetToggle(SettingToggles.FindAnimationDurations, false))
        owner.onAction(SettingsAction.SetChoice(SettingChoices.DownloadQuality, VideoQuality.DATA_SAVER))
        owner.onAction(SettingsAction.SetEnabledSources(setOf(SourceKey.PIXIV, SourceKey.IWARA)))
        runCurrent()

        assertTrue(owner.state.value.settings.cache.cacheFullImageOnSave)
        assertFalse(owner.state.value.settings.contentFilters.resolveUnknownAnimatedDurations)
        assertEquals(VideoQuality.DATA_SAVER, owner.state.value.settings.cache.downloadQuality)
        assertEquals(setOf(SourceKey.PIXIV), owner.state.value.settings.runtime.enabledSources)
    }

    @Test
    fun `late source availability appears and toggle persists from the live source set`() = runTest {
        val settingsRepository = InMemorySettingsRepository()
        val availableSources = MutableStateFlow(setOf(SourceKey.PIXIV))
        val owner = settingsOwner(
            settingsRepository = settingsRepository,
            availableSources = availableSources,
        )
        runCurrent()
        assertEquals(listOf(SourceKey.PIXIV), owner.state.value.availableSources)

        availableSources.value = setOf(SourceKey.PIXIV, SourceKey.RULE34XXX)
        owner.onAction(
            SettingsAction.SetEnabledSources(setOf(SourceKey.PIXIV, SourceKey.RULE34XXX)),
        )
        runCurrent()

        assertEquals(
            listOf(SourceKey.PIXIV, SourceKey.RULE34XXX),
            owner.state.value.availableSources,
        )
        assertEquals(
            setOf(SourceKey.PIXIV, SourceKey.RULE34XXX),
            settingsRepository.observeSettings().first().runtime.enabledSources,
        )
        assertEquals(
            setOf(SourceKey.PIXIV, SourceKey.RULE34XXX),
            owner.state.value.settings.runtime.enabledSources,
        )
    }

    @Test
    fun `verified legacy recovery is presented by the Settings owner`() = runTest {
        val recoveries = MutableStateFlow<List<CorruptionRecovery>>(emptyList())
        val owner = settingsOwner(recoveredStores = recoveries)
        runCurrent()

        val recovery = CorruptionRecovery(
            reason = "query_store.json contains malformed JSON",
            backupPath = "/data/query_store.json.corrupt-7-deadbeef",
            logicalStore = "Saved searches",
            logicalFile = "query_store.json",
            sha256 = "a".repeat(64),
            byteCount = 7L,
        )
        recoveries.value = listOf(recovery)
        runCurrent()

        assertEquals(listOf(recovery), owner.state.value.recoveredStores)
    }

    @Test
    fun `configured account state never publishes the stored secret`() = runTest {
        val storedSecret = "stored-secret-must-not-reach-settings-state"
        val accounts = FakeSettingsAccountGateway(
            gelbooru = UserApiKey(userId = "42", apiKey = storedSecret),
        )
        val owner = settingsOwner(accounts = accounts)
        runCurrent()

        assertTrue(owner.state.value.accounts.gelbooruConfigured)
        assertEquals("42", owner.state.value.accounts.gelbooruUserIdInput)
        assertEquals("Configured", owner.state.value.accounts.gelbooruStatusLabel)
        assertEquals("", owner.state.value.accounts.gelbooruApiKeyInput)
        assertFalse(owner.state.value.toString().contains(storedSecret))
    }

    @Test
    fun `blank unconfigured save keeps missing input visible and never writes`() = runTest {
        val accounts = FakeSettingsAccountGateway()
        val owner = settingsOwner(accounts = accounts)
        runCurrent()

        owner.onAction(SettingsAction.SetGelbooruUserId("42"))
        owner.onAction(SettingsAction.SaveGelbooruCredentials)
        runCurrent()

        assertFalse(owner.state.value.accounts.gelbooruConfigured)
        assertEquals(0, accounts.gelbooruSaveCount)
        assertEquals("Missing user ID or API key", owner.state.value.accounts.gelbooruStatusLabel)
        assertEquals("", owner.state.value.accounts.gelbooruApiKeyInput)
    }

    @Test
    fun `blank configured save reuses repository key and clears transient input`() = runTest {
        val accounts = FakeSettingsAccountGateway(
            gelbooru = UserApiKey(userId = "42", apiKey = "stored-key"),
        )
        val owner = settingsOwner(accounts = accounts)
        runCurrent()

        owner.onAction(SettingsAction.SetGelbooruUserId("84"))
        owner.onAction(SettingsAction.SaveGelbooruCredentials)
        runCurrent()

        assertEquals(UserApiKey("84", "stored-key"), accounts.savedGelbooru)
        assertEquals("Configured", owner.state.value.accounts.gelbooruStatusLabel)
        assertEquals("", owner.state.value.accounts.gelbooruApiKeyInput)
        assertFalse(owner.state.value.toString().contains("stored-key"))
    }

    @Test
    fun `failed credential mutation preserves recovery presentation after refresh`() = runTest {
        val accounts = FakeSettingsAccountGateway(
            gelbooru = UserApiKey(userId = "42", apiKey = "stored-key"),
        ).apply {
            failGelbooruSaveWithRecovery = CredentialStoreRecoveryState.TemporarilyUnavailable
        }
        val owner = settingsOwner(accounts = accounts)
        runCurrent()

        owner.onAction(SettingsAction.SetGelbooruApiKey("replacement"))
        owner.onAction(SettingsAction.SaveGelbooruCredentials)
        runCurrent()

        assertEquals(1, accounts.gelbooruSaveCount)
        assertEquals(
            "Source credentials are temporarily unavailable — try again",
            owner.state.value.accounts.gelbooruStatusLabel,
        )
        assertEquals("", owner.state.value.accounts.gelbooruApiKeyInput)
        assertFalse(owner.state.value.accounts.gelbooruConfigured)
        assertFalse(owner.state.value.accounts.rule34XxxConfigured)
        assertFalse(owner.state.value.accounts.mutationsEnabled)
    }

    @Test
    fun `saved API key accounts remain configured until their own disconnect`() = runTest {
        val owner = settingsOwner()
        runCurrent()
        owner.onAction(SettingsAction.SetGelbooruUserId("42"))
        owner.onAction(SettingsAction.SetGelbooruApiKey("gelbooru-key"))
        owner.onAction(SettingsAction.SaveGelbooruCredentials)
        runCurrent()
        assertTrue(owner.state.value.accounts.gelbooruConfigured)
        assertFalse(owner.state.value.accounts.rule34XxxConfigured)

        owner.onAction(SettingsAction.SetRule34XxxUserId("84"))
        owner.onAction(SettingsAction.SaveRule34XxxCredentials)
        runCurrent()
        assertFalse(owner.state.value.accounts.rule34XxxConfigured)
        assertEquals("Missing user ID or API key", owner.state.value.accounts.rule34XxxStatusLabel)
        owner.onAction(SettingsAction.SetRule34XxxApiKey("rule34-key"))
        owner.onAction(SettingsAction.SaveRule34XxxCredentials)
        runCurrent()
        assertTrue(owner.state.value.accounts.rule34XxxConfigured)
        assertEquals("", owner.state.value.accounts.rule34XxxApiKeyInput)

        owner.onAction(SettingsAction.ClearGelbooruCredentials)
        runCurrent()
        assertFalse(owner.state.value.accounts.gelbooruConfigured)
        assertTrue(owner.state.value.accounts.rule34XxxConfigured)
        assertEquals("", owner.state.value.accounts.gelbooruUserIdInput)
        owner.onAction(SettingsAction.ClearRule34XxxCredentials)
        runCurrent()
        assertFalse(owner.state.value.accounts.rule34XxxConfigured)
        assertEquals("", owner.state.value.accounts.rule34XxxUserIdInput)
    }

    private fun ownerPost(id: String) = Post(
        id = PostId(SourceKey.PIXIV, id),
        preview = ImageRef(url = null, localPath = null, mime = null),
        full = null,
        pageUrl = null,
        width = null,
        height = null,
        canonicalTags = listOf("saved"),
        rawTags = listOf("saved"),
        authorName = null,
        createdAtEpochMs = null,
    )
}
