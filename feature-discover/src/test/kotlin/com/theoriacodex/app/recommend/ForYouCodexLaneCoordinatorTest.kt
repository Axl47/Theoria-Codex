package com.theoriacodex.app.recommend

import com.theoriacodex.app.search.NoOpTagSuggestionStore
import com.theoriacodex.app.search.TagSuggestionStore
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.ForYouBlacklistEntry
import com.theoriacodex.domain.adapter.Page
import com.theoriacodex.domain.adapter.SourceAdapter
import com.theoriacodex.domain.adapter.SourceAdapterRegistry
import com.theoriacodex.domain.adapter.SourceCapabilities
import com.theoriacodex.domain.adapter.TagSuggestion
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.orchestration.UnifiedSearchOrchestrator
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ForYouCodexLaneCoordinatorTest {
    private val source = SourceKey.GELBOORU
    private val profile = AppSettings().activeProfileId
    private fun seed(profileId: String = profile, codexId: String = "fox", vararg tags: String) =
        CodexLaneSeed(profileId, codexId, "Foxes", tags.map { CodexLaneTag(source, it) })

    private fun coordinator(store: TagSuggestionStore = NoOpTagSuggestionStore) = testForYouCoordinator(registry(), tagSuggestionStore = store)

    @Test fun `a launched seed is handed over once`() {
        val service = coordinator()
        service.launchCodexLane(seed(tags = arrayOf("fox")))

        assertEquals("fox", service.takeCodexSeed(profile)?.codexId)
        assertNull(service.takeCodexSeed(profile))
    }

    @Test fun `a launch is visible to a watcher and taking it clears it`() {
        val service = coordinator()
        assertNull(service.codexSeeds.value)

        service.launchCodexLane(seed(tags = arrayOf("fox")))
        assertEquals("fox", service.codexSeeds.value?.codexId)

        service.takeCodexSeed(profile)
        assertNull(service.codexSeeds.value)
    }

    @Test fun `a seed is taken only by the profile it belongs to, so a stale screen never consumes another profile's seed (ADR 0249)`() {
        val service = coordinator()
        service.launchCodexLane(seed(profileId = "someone else", tags = arrayOf("fox")))

        assertNull(service.takeCodexSeed(profile))
        assertEquals("fox", service.codexSeeds.value?.codexId)
        assertEquals("fox", service.takeCodexSeed("someone else")?.codexId)
        assertNull(service.codexSeeds.value)
    }

    @Test fun `the newest launch replaces an earlier one`() {
        val service = coordinator()
        service.launchCodexLane(seed(codexId = "first", tags = arrayOf("fox")))
        service.launchCodexLane(seed(codexId = "second", tags = arrayOf("fox")))

        assertEquals("second", service.takeCodexSeed(profile)?.codexId)
    }

    @Test fun `Codex lanes lead the plan, carry the Codex name and use the Codex id`() = runTest {
        val service = coordinator()

        val lanes = service.lanes(request(service).copy(codex = seed(tags = arrayOf("fox", "snow"))))

        val codex = lanes.filter { it.codexId == "fox" }
        assertEquals(listOf(listOf("fox"), listOf("snow")), codex.map { it.tags })
        assertEquals(codex, lanes.take(2))
        assertEquals(listOf("Foxes", "Foxes"), codex.map { it.label })
        assertEquals("codex:fox:${source.id}:fox", codex.first().id)
        assertEquals(listOf("fox"), codex.first().cursor.queriesBySource[source]?.includeTags)
    }

    @Test fun `a provider count of zero drops that tag and an unknown count keeps it`() = runTest {
        val store = object : TagSuggestionStore by NoOpTagSuggestionStore {
            override fun getCount(source: SourceKey, tag: String): Int? = 0.takeIf { tag == "gone" }
        }
        val service = coordinator(store)

        val lanes = service.lanes(request(service).copy(codex = seed(tags = arrayOf("gone", "fox"))))

        assertEquals(listOf(listOf("fox")), lanes.filter { it.codexId != null }.map { it.tags })
    }

    @Test fun `hidden tags drop Codex lanes like any other lane`() = runTest {
        val service = coordinator()
        val hidden = AppSettings().let { it.copy(forYouBlacklistByProfile = mapOf(it.activeProfileId to listOf(ForYouBlacklistEntry(source, listOf("fox"))))) }

        val lanes = service.lanes(request(service, hidden).copy(codex = seed(tags = arrayOf("fox", "snow", "tree"))))

        assertEquals(listOf(listOf("snow"), listOf("tree")), lanes.filter { it.codexId != null }.map { it.tags })
    }

    @Test fun `a source the request no longer offers is skipped`() = runTest {
        val service = coordinator()
        val codex = CodexLaneSeed(profile, "fox", "Foxes", listOf(CodexLaneTag(SourceKey.PIXIV, "fox"), CodexLaneTag(source, "snow")))

        val lanes = service.lanes(request(service).copy(codex = codex))

        assertEquals(listOf(listOf("snow")), lanes.filter { it.codexId != null }.map { it.tags })
    }

    private fun request(service: ForYouCoordinator, settings: AppSettings = AppSettings()) =
        ForYouFeedRequest(settings, service.availableSources(settings), emptySet(), SortMode.NEWEST)

    private fun registry(): SourceAdapterRegistry {
        val adapters = mapOf(source to Adapter(source))
        val orchestrator = UnifiedSearchOrchestrator(adapters, providerContext = EmptyCoroutineContext)
        return object : SourceAdapterRegistry {
            override fun availableSources(): Set<SourceKey> = adapters.keys
            override fun adapterFor(sourceKey: SourceKey): SourceAdapter? = adapters[sourceKey]
            override fun unifiedOrchestrator(): UnifiedSearchOrchestrator = orchestrator
        }
    }

    private class Adapter(override val sourceKey: SourceKey) : SourceAdapter {
        override val capabilities = SourceCapabilities(
            supportsSortNewest = true,
            supportsSortPopular = true,
            supportsSortTop = true,
            supportsSortRandom = true,
            supportsExcludeTagsServerSide = true,
            mediaLinksExpire = false,
            listingOmitsPages = false,
        )

        override suspend fun search(query: Query, pageToken: String?): Page<Post> = Page(items = emptyList(), nextPageToken = null)

        override suspend fun trendingTags(limit: Int): List<TagSuggestion> = emptyList()

        override suspend fun autocompleteTags(prefix: String, limit: Int): List<TagSuggestion> = emptyList()

        override suspend fun resolvePost(id: PostId): Post? = null
    }
}
