package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.AsynchronousStore
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class DataStoreRepositoryContractsTest(
    private val backend: Backend,
) {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val openedStores = mutableListOf<AsynchronousStore>()
    private var directoryIndex = 0

    @After
    fun closeStores() = runBlocking {
        openedStores.forEach { store -> store.close() }
    }

    @Test
    fun `settings normalization and profile-owned mutations share one contract`() = runTest {
        val repository = createSettingsRepository()
        val initial = repository.observeSettings().first()
        assertEquals(SourceKey.builtIns.toSet(), initial.runtime.enabledSources)
        assertEquals(1.0, initial.runtime.sourceWeights.values.sum(), 0.0000001)

        repository.setEnabledSources(setOf(SourceKey.PIXIV, SourceKey.GELBOORU))
        repository.updateSettings { it.copy(runtime = it.runtime.copy(sourceWeights = mapOf(
            SourceKey.PIXIV to Double.MAX_VALUE,
            SourceKey.GELBOORU to Double.MAX_VALUE,
        ))) }
        val profile = repository.addRecommendationProfile("  Contract Profile  ")
        assertTrue(repository.addFavoriteTag(profile.profileId, SourceKey.GELBOORU, listOf("Blue Hair")))
        assertFalse(repository.addFavoriteTag(profile.profileId, SourceKey.GELBOORU, listOf("blue_hair")))
        assertTrue(repository.addForYouBlacklistEntry(profile.profileId, SourceKey.PIXIV, listOf("Night", "Cat")))

        val updated = repository.observeSettings().first()
        assertEquals(profile.profileId, updated.activeProfileId)
        assertEquals("Contract Profile", updated.recommendationProfiles.last().name)
        assertEquals(listOf("blue_hair"), updated.favoriteTagsByProfile.getValue(profile.profileId).map { it.tags.single() })
        assertEquals(
            listOf("cat", "night"),
            updated.forYouBlacklistByProfile.getValue(profile.profileId).single().tags,
        )
        assertEquals(1.0, updated.runtime.sourceWeights.values.sum(), 0.0000001)
    }

    @Test
    fun `source combinations remember independent weights regardless of source order (ADR 0036)`() = runTest {
        val repository = createSettingsRepository()
        val pair = linkedSetOf(SourceKey.PIXIV, SourceKey.GELBOORU)
        repository.setEnabledSources(pair)
        repository.updateSettings { it.copy(runtime = it.runtime.copy(sourceWeights = mapOf(SourceKey.PIXIV to 3.0, SourceKey.GELBOORU to 1.0))) }
        val pairWeights = repository.observeSettings().first().runtime.sourceWeights
        assertEquals(0.75, pairWeights.getValue(SourceKey.PIXIV), 0.0000001)

        val triple = pair + SourceKey.HITOMI
        repository.setEnabledSources(triple)
        repository.updateSettings { it.copy(runtime = it.runtime.copy(sourceWeights = mapOf(SourceKey.PIXIV to 1.0, SourceKey.GELBOORU to 2.0, SourceKey.HITOMI to 7.0))) }
        val tripleWeights = repository.observeSettings().first().runtime.sourceWeights
        repository.setEnabledSources(emptySet())
        repository.setEnabledSources(linkedSetOf(SourceKey.GELBOORU, SourceKey.PIXIV))
        assertEquals(pairWeights, repository.observeSettings().first().runtime.sourceWeights)
        repository.updateSettings { settings -> settings.copy(cache = settings.cache.copy(cacheFullImageOnSave = true)) }
        repository.setEnabledSources(triple)
        assertEquals(tripleWeights, repository.observeSettings().first().runtime.sourceWeights)
    }

    @Test
    fun `ui restore preserves tab scroll and launch context`() = runTest {
        val repository = createUiRestoreRepository()
        val launch = ViewerLaunchContext(
            queryHash = "query",
            startIndex = 4,
            streamSource = ViewerStreamSource.CODEX,
            scrollOffsetHint = 21,
            recentsSection = RecentPostSection.CODEX,
        )

        repository.setLastTab("codex")
        repository.setLibrarySection("SAVED")
        repository.setSearchScrollState(
            "query",
            SearchScrollState(firstVisibleItemIndex = 5, firstVisibleItemOffsetPx = 17),
        )
        repository.setViewerLaunchContext(launch)

        assertEquals("codex", repository.getLastTab())
        assertEquals("SAVED", repository.getLibrarySection())
        repository.updateSavedSearchNewPosts { it.copy(attempts = mapOf("a" to 9L)) }
        assertEquals(mapOf("a" to 9L), repository.observeSavedSearchNewPosts().first().attempts)
        assertEquals(5, repository.getSearchScrollState("query")?.firstVisibleItemIndex)
        assertEquals(launch, repository.observeViewerLaunchContext().first())
        assertEquals(emptySet<SourceKey>(), repository.observeSwitchSourceSkipped().first())
        repository.updateSwitchSourceSkipped { setOf(SourceKey.PIXIV, SourceKey.IWARA) }
        repository.updateSwitchSourceSkipped { it - SourceKey.IWARA }
        assertEquals(setOf(SourceKey.PIXIV), repository.observeSwitchSourceSkipped().first())
        repository.updateLeftUnfiled { it + "a" + "b" }
        repository.updateLeftUnfiled { it - "a" }
        assertEquals(setOf("b"), repository.observeLeftUnfiled().first())
        assertEquals(false, repository.wereNotificationsAsked())
        repository.setNotificationsAsked()
        assertEquals(true, repository.wereNotificationsAsked())
        repository.setInboxSectionOpen("ANIME", false)
        repository.setInboxSectionOpen("SKIPPED", true)
        assertEquals(mapOf("ANIME" to false, "SKIPPED" to true), repository.observeInboxSectionsOpen().first())
    }

    @Test
    fun `ui restore trims, clamps and bounds what it keeps on either backing (ADR 0035)`() = runTest {
        val repository = createUiRestoreRepository()

        repository.setLastTab("  ")
        repository.setSearchScrollState("  padded  ", SearchScrollState(firstVisibleItemIndex = -3, firstVisibleItemOffsetPx = -1))
        repository.setSearchScrollState("   ", SearchScrollState(firstVisibleItemIndex = 9, firstVisibleItemOffsetPx = 9))
        repository.setFeedFabRestoreState("   ", FeedFabRestoreState())

        assertNull(repository.getLastTab())
        assertEquals(SearchScrollState(firstVisibleItemIndex = 0, firstVisibleItemOffsetPx = 0), repository.getSearchScrollState("padded"))
        assertEquals(emptyMap<String, FeedFabRestoreState>(), repository.getFeedFabRestoreStates())

        repeat(MAX_PERSISTED_SEARCH_SCROLL_STATES) { index ->
            repository.setSearchScrollState("query-$index", SearchScrollState(firstVisibleItemIndex = index, firstVisibleItemOffsetPx = 0))
        }

        assertNull(repository.getSearchScrollState("padded"))
        assertEquals(0, repository.getSearchScrollState("query-0")?.firstVisibleItemIndex)
    }

    private fun createSettingsRepository(): SettingsRepository {
        return when (backend) {
            Backend.IN_MEMORY -> InMemorySettingsRepository()
            Backend.DATASTORE -> DataStoreSettingsRepository(newDirectory(), storeScope).also(openedStores::add)
        }
    }

    private fun createUiRestoreRepository(): UiRestoreRepository {
        return when (backend) {
            Backend.IN_MEMORY -> InMemoryUiRestoreRepository()
            Backend.DATASTORE -> DataStoreUiRestoreRepository(newDirectory(), storeScope).also(openedStores::add)
        }
    }

    private fun newDirectory(): File {
        directoryIndex += 1
        return tempFolder.newFolder("${backend.name.lowercase()}-$directoryIndex")
    }

    enum class Backend {
        IN_MEMORY,
        DATASTORE,
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "backend={0}")
        fun backends(): List<Array<Backend>> = Backend.entries.map { backend -> arrayOf(backend) }
    }
}
