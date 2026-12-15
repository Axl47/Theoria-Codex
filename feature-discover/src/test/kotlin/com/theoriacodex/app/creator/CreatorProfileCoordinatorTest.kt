package com.theoriacodex.app.creator

import kotlin.coroutines.EmptyCoroutineContext
import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.creator.state.CreatorAction
import com.theoriacodex.app.creator.state.CreatorEffect
import com.theoriacodex.app.creator.state.reduce
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.adapter.CreatorPostsSourceAdapter
import com.theoriacodex.domain.adapter.Page
import com.theoriacodex.domain.adapter.SourceAdapter
import com.theoriacodex.domain.adapter.SourceAdapterRegistry
import com.theoriacodex.domain.adapter.SourceCapabilities
import com.theoriacodex.domain.adapter.TagSuggestion
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.orchestration.UnifiedSearchOrchestrator
import com.theoriacodex.stubs.StubAdapterRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CreatorProfileCoordinatorTest {
    @Test
    fun `open loads first page and buildViewerLaunchContext uses creator stream`() = runTest {
        val adapter = FakeCreatorAdapter(
            adapterSourceKey = SourceKey.PIXIV,
            pages = mapOf(
                null to Page(
                    items = listOf(
                        testPost(sourcePostId = "1", creatorProfile = sampleCreator()),
                        testPost(sourcePostId = "2", creatorProfile = sampleCreator()),
                    ),
                    nextPageToken = "next",
                ),
            ),
        )
        val coordinator = CreatorProfileViewModel(engine(singleAdapterRegistry(adapter)), SavedStateHandle(), this)

        coordinator.onAction(CreatorAction.OpenCreator(sampleCreator()))
        advanceUntilIdle()
        val context = (coordinator.state.value.reduce(CreatorAction.OpenResult(1, 42)).effect as CreatorEffect.OpenViewer).context

        assertEquals(listOf("1", "2"), coordinator.state.value.results.map { it.id.sourcePostId })
        assertTrue(coordinator.state.value.canLoadMore)
        assertEquals(SourceKey.PIXIV, coordinator.state.value.creator?.source)
        assertEquals("creator:PIXIV:201823", context.queryHash)
        assertEquals(1, context.startIndex)
    }

    @Test
    fun `loadNextPage appends results and updates load more state`() = runTest {
        val adapter = FakeCreatorAdapter(
            adapterSourceKey = SourceKey.PIXIV,
            pages = mapOf(
                null to Page(items = listOf(testPost(sourcePostId = "1", creatorProfile = sampleCreator())), nextPageToken = "page-2"),
                "page-2" to Page(items = listOf(testPost(sourcePostId = "2", creatorProfile = sampleCreator())), nextPageToken = null),
            ),
        )
        val coordinator = CreatorProfileViewModel(engine(singleAdapterRegistry(adapter)), SavedStateHandle(), this)

        coordinator.onAction(CreatorAction.OpenCreator(sampleCreator()))
        advanceUntilIdle()
        coordinator.onAction(CreatorAction.LoadNextPage)
        advanceUntilIdle()

        assertEquals(listOf("1", "2"), coordinator.state.value.results.map { it.id.sourcePostId })
        assertFalse(coordinator.state.value.canLoadMore)
        assertEquals(listOf(null, "page-2"), adapter.requestedTokens)
    }

    @Test
    fun `refresh resets pagination back to first page`() = runTest {
        val adapter = FakeCreatorAdapter(
            adapterSourceKey = SourceKey.PIXIV,
            pages = mapOf(
                null to Page(items = listOf(testPost(sourcePostId = "1", creatorProfile = sampleCreator())), nextPageToken = "page-2"),
                "page-2" to Page(items = listOf(testPost(sourcePostId = "2", creatorProfile = sampleCreator())), nextPageToken = null),
            ),
        )
        val coordinator = CreatorProfileViewModel(engine(singleAdapterRegistry(adapter)), SavedStateHandle(), this)

        coordinator.onAction(CreatorAction.OpenCreator(sampleCreator()))
        advanceUntilIdle()
        coordinator.onAction(CreatorAction.LoadNextPage)
        advanceUntilIdle()
        coordinator.onAction(CreatorAction.Refresh)
        advanceUntilIdle()

        assertEquals(listOf("1"), coordinator.state.value.results.map { it.id.sourcePostId })
        assertTrue(coordinator.state.value.canLoadMore)
        assertEquals(listOf(null, "page-2", null), adapter.requestedTokens)
    }

    @Test
    fun `unsupported adapter state is surfaced cleanly`() = runTest {
        val coordinator = CreatorProfileViewModel(engine(unsupportedRegistry()), SavedStateHandle(), this)

        coordinator.onAction(CreatorAction.OpenCreator(sampleCreator()))
        advanceUntilIdle()

        assertTrue(coordinator.state.value.results.isEmpty())
        assertFalse(coordinator.state.value.canLoadMore)
        assertTrue(coordinator.state.value.errorMessage?.contains("not available", ignoreCase = true) == true)
    }

    @Test
    fun `supports delegates creator-specific eligibility to the source adapter`() {
        val adapter = FakeCreatorAdapter(
            adapterSourceKey = SourceKey.HITOMI,
            pages = emptyMap(),
            supported = { !it.profileId.isNullOrBlank() },
        )
        val coordinator = engine(singleAdapterRegistry(adapter))

        assertFalse(coordinator.supports(CreatorProfile(SourceKey.HITOMI, "artist", uploadsQuery = "artist")))
        assertTrue(coordinator.supports(CreatorProfile(SourceKey.HITOMI, "artist", profileId = "artist", uploadsQuery = "artist:artist")))
    }

    @Test
    fun `capability removal clears active creator and rejects late source result`() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val creator = sampleCreator(source = SourceKey.RULE34XXX, profileId = "rule34-creator")
        val adapter = FakeCreatorAdapter(
            adapterSourceKey = SourceKey.RULE34XXX,
            pages = mapOf(
                null to Page(
                    items = listOf(
                        testPost(
                            source = SourceKey.RULE34XXX,
                            sourcePostId = "stale",
                            creatorProfile = creator,
                        )
                    ),
                    nextPageToken = "next",
                ),
            ),
            searchStarted = started,
            searchRelease = release,
        )
        val capabilities = MutableStateFlow(setOf(SourceKey.RULE34XXX))
        val coordinator = CreatorProfileViewModel(
            engine(mutableRegistry(capabilities, adapter)), SavedStateHandle(), this,
        )

        coordinator.onAction(CreatorAction.OpenCreator(creator))
        runCurrent()
        started.await()

        capabilities.value = emptySet()
        coordinator.onSourceAvailabilityChanged()
        assertTrue(coordinator.state.value.results.isEmpty())
        assertFalse(coordinator.state.value.isRefreshing)
        assertFalse(coordinator.state.value.canLoadMore)
        assertTrue(coordinator.state.value.errorMessage?.contains("not available", ignoreCase = true) == true)

        release.complete(Unit)
        advanceUntilIdle()

        assertTrue(coordinator.state.value.results.isEmpty())
        assertFalse(coordinator.state.value.canLoadMore)
        assertTrue(coordinator.state.value.errorMessage?.contains("not available", ignoreCase = true) == true)
        assertEquals(creator, coordinator.state.value.creator)
    }

    private fun sampleCreator(
        source: SourceKey = SourceKey.PIXIV,
        profileId: String = "201823",
    ): CreatorProfile {
        return CreatorProfile(
            source = source,
            displayName = "creator_name",
            profileId = profileId,
            profileUrl = "https://www.pixiv.net/en/users/$profileId",
            uploadsQuery = profileId,
        )
    }

    private fun engine(registry: SourceAdapterRegistry) = CreatorProfileCoordinator(registry, providerContext = EmptyCoroutineContext)

    private fun singleAdapterRegistry(adapter: SourceAdapter): SourceAdapterRegistry {
        val stubRegistry = StubAdapterRegistry()
        return object : SourceAdapterRegistry {
            override fun availableSources(): Set<SourceKey> = setOf(adapter.sourceKey)
            override fun adapterFor(sourceKey: SourceKey): SourceAdapter? = adapter.takeIf { it.sourceKey == sourceKey }
            override fun unifiedOrchestrator(): UnifiedSearchOrchestrator = stubRegistry.unifiedOrchestrator()
        }
    }

    private fun mutableRegistry(
        capabilities: MutableStateFlow<Set<SourceKey>>,
        adapter: SourceAdapter,
    ): SourceAdapterRegistry {
        val stubRegistry = StubAdapterRegistry()
        return object : SourceAdapterRegistry {
            override fun availableSources(): Set<SourceKey> {
                return setOf(adapter.sourceKey).intersect(capabilities.value)
            }
            override fun adapterFor(sourceKey: SourceKey): SourceAdapter? {
                return adapter.takeIf { sourceKey == adapter.sourceKey && sourceKey in capabilities.value }
            }
            override fun unifiedOrchestrator(): UnifiedSearchOrchestrator = stubRegistry.unifiedOrchestrator()
        }
    }

    private fun unsupportedRegistry(): SourceAdapterRegistry {
        val stubRegistry = StubAdapterRegistry()
        return object : SourceAdapterRegistry {
            override fun availableSources(): Set<SourceKey> = setOf(SourceKey.PIXIV)
            override fun adapterFor(sourceKey: SourceKey): SourceAdapter? = object : SourceAdapter {
                override val sourceKey: SourceKey = SourceKey.PIXIV
                override val capabilities: SourceCapabilities = defaultCapabilities()
                override suspend fun search(query: Query, pageToken: String?): Page<Post> = Page(emptyList(), null)
                override suspend fun trendingTags(limit: Int): List<TagSuggestion> = emptyList()
                override suspend fun autocompleteTags(prefix: String, limit: Int): List<TagSuggestion> = emptyList()
                override suspend fun resolvePost(id: PostId): Post? = null
            }
            override fun unifiedOrchestrator(): UnifiedSearchOrchestrator = stubRegistry.unifiedOrchestrator()
        }
    }

    private fun defaultCapabilities(): SourceCapabilities {
        return SourceCapabilities(
            supportsSortNewest = true,
            supportsSortPopular = true,
            supportsSortTop = true,
            supportsSortRandom = true,
            supportsExcludeTagsServerSide = true,
            mediaLinksExpire = false,
            listingOmitsPages = false,
        )
    }
}

private class FakeCreatorAdapter(
    adapterSourceKey: SourceKey,
    val pages: Map<String?, Page<Post>>,
    private val searchStarted: CompletableDeferred<Unit>? = null,
    private val searchRelease: CompletableDeferred<Unit>? = null,
    private val supported: (CreatorProfile) -> Boolean = { true },
) : SourceAdapter, CreatorPostsSourceAdapter {
    val requestedTokens = mutableListOf<String?>()

    override fun supportsCreator(creator: CreatorProfile): Boolean = supported(creator)

    override val sourceKey: SourceKey = adapterSourceKey
    override val capabilities: SourceCapabilities = SourceCapabilities(
        supportsSortNewest = true,
        supportsSortPopular = true,
        supportsSortTop = true,
        supportsSortRandom = true,
        supportsExcludeTagsServerSide = true,
        mediaLinksExpire = false,
        listingOmitsPages = false,
    )

    override suspend fun search(query: Query, pageToken: String?): Page<Post> = Page(emptyList(), null)
    override suspend fun trendingTags(limit: Int): List<TagSuggestion> = emptyList()
    override suspend fun autocompleteTags(prefix: String, limit: Int): List<TagSuggestion> = emptyList()
    override suspend fun resolvePost(id: PostId): Post? = null

    override suspend fun searchCreatorPosts(
        creator: CreatorProfile,
        pageToken: String?,
    ): Page<Post> {
        searchStarted?.complete(Unit)
        searchRelease?.let { gate ->
            withContext(NonCancellable) { gate.await() }
        }
        requestedTokens += pageToken
        return pages[pageToken] ?: Page(emptyList(), null)
    }
}
