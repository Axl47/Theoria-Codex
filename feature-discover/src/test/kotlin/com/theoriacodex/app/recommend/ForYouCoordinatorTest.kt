package com.theoriacodex.app.recommend

import com.theoriacodex.app.search.NoOpTagSuggestionStore
import com.theoriacodex.app.search.TagSuggestionStore
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.ForYouBlacklistEntry
import com.theoriacodex.data.repository.ForYouLaneDialKey
import com.theoriacodex.data.repository.InMemoryLikesRepository
import com.theoriacodex.data.repository.LifetimeStatistics
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.SavedSearchEntry
import com.theoriacodex.domain.adapter.Page
import com.theoriacodex.domain.adapter.SourceAdapter
import com.theoriacodex.domain.adapter.SourceAdapterRegistry
import com.theoriacodex.domain.adapter.TagSuggestion
import com.theoriacodex.domain.model.MediaFilter
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.orchestration.SourceRunState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.theoriacodex.domain.testing.FakeRegistry
import com.theoriacodex.domain.testing.FakeSourceAdapter

class ForYouCoordinatorTest {
    @Test fun `each interest is its own single-source lane with its own continuation`() = runTest {
        val adapter = FakeAdapter(SourceKey.GELBOORU)
        val service = testForYouCoordinator(registryOf(adapter), likesRepository = liked(SourceKey.GELBOORU, "cloud", "river", "stone"))

        val lanes = service.lanes(request(service))

        assertTrue(lanes.size >= 3)
        assertEquals(lanes.size, lanes.map { it.id }.distinct().size)
        assertTrue(lanes.all { it.source == SourceKey.GELBOORU && it.cursor.pageTokens.keys == setOf(SourceKey.GELBOORU) })
        val (first, second) = lanes
        val firstPage = service.loadPage(first.cursor, setOf(first.source))
        assertEquals(first.tags, adapter.lastSearchQuery?.includeTags)
        service.loadPage(first.cursor.accept(firstPage, setOf(first.source)), setOf(first.source))
        assertEquals("next", adapter.requestedPageTokens.last())
        service.loadPage(second.cursor, setOf(second.source))
        assertNull(adapter.requestedPageTokens.last())
        assertEquals(second.tags, adapter.lastSearchQuery?.includeTags)
    }

    @Test fun `lanes take every source in turn and a selected source keeps only its own`() = runTest {
        val likes = liked(SourceKey.PIXIV, "cloud", "river").also { addLikes(it, SourceKey.GELBOORU, "cloud", "river") }
        val service = testForYouCoordinator(registryOf(FakeAdapter(SourceKey.PIXIV), FakeAdapter(SourceKey.GELBOORU)), likesRepository = likes)

        val mixed = service.lanes(request(service))
        assertEquals(setOf(SourceKey.PIXIV, SourceKey.GELBOORU), mixed.take(2).mapTo(mutableSetOf()) { it.source })

        val only = service.lanes(request(service).copy(selectedSources = setOf(SourceKey.PIXIV)))
        assertTrue(only.isNotEmpty() && only.all { it.source == SourceKey.PIXIV })
    }

    @Test fun `pixiv-spelled likes and saved tags seed tag-compatible sources through learned translations`() = runTest {
        val store = object : TagSuggestionStore by NoOpTagSuggestionStore {
            override fun get(source: SourceKey, limit: Int) = listOf(
                TagSuggestion("初音ミク", "tag", null, alternateText = "Hatsune Miku"),
            ).takeIf { source == SourceKey.PIXIV }.orEmpty()
        }
        val likes = InMemoryLikesRepository().apply { toggleLike(PROFILE, PostId(SourceKey.PIXIV, "liked"), listOf("初音ミク")) }
        val saved = TagAffinityInputs(standing = setOf("初音ミク"))
        fun registry() = registryOf(FakeAdapter(SourceKey.PIXIV), FakeAdapter(SourceKey.GELBOORU))

        mapOf(
            "liked" to testForYouCoordinator(registry(), likesRepository = likes, tagSuggestionStore = store),
            "saved" to testForYouCoordinator(registry(), tagSuggestionStore = store, tagAffinity = saved),
        ).forEach { (input, service) ->
            val tagsBySource = service.lanes(request(service)).associate { it.source to it.tags }

            assertEquals(input, listOf("初音ミク"), tagsBySource[SourceKey.PIXIV])
            assertEquals(input, listOf("hatsune_miku"), tagsBySource[SourceKey.GELBOORU])
        }
    }

    @Test fun `a profile with no likes gets trending lanes and likes never fetch trending`() = runTest {
        val adapter = FakeAdapter(SourceKey.GELBOORU).apply {
            trendingCandidates = listOf("sky", "sea", "sand", "snow").map { TagSuggestion(it, "tag", null) }
        }
        val cold = testForYouCoordinator(registryOf(adapter))
        assertEquals(listOf(listOf("sky"), listOf("sea"), listOf("sand")), cold.lanes(request(cold)).map { it.tags })
        assertEquals("sky", cold.lanes(request(cold)).first().label)

        val warm = FakeAdapter(SourceKey.GELBOORU)
        val service = testForYouCoordinator(registryOf(warm), likesRepository = liked(SourceKey.GELBOORU, "cloud"))
        assertEquals(listOf(listOf("cloud")), service.lanes(request(service)).map { it.tags })
        assertEquals(0, warm.trendingRequests)
    }

    @Test fun `a snoozed interest gives its place to the next one and stays planned to wake, and with every interest snoozed trending leads (ADR 0347)`() = runTest {
        val liked = listOf("cloud", "river", "stone", "tree", "leaf", "moss", "fern")
        val adapter = FakeAdapter(SourceKey.GELBOORU).apply {
            trendingCandidates = listOf("cloud", "sky", "sea").map { TagSuggestion(it, "tag", null) }
        }
        val service = testForYouCoordinator(registryOf(adapter), likesRepository = liked(SourceKey.GELBOORU, *liked.toTypedArray()))
        fun key(tag: String) = ForYouLaneDialKey.of(SourceKey.GELBOORU, tag)
        val awake = service.lanes(request(service)).map { it.tags.single() }
        val first = awake.first()

        val one = service.lanes(request(service).copy(snoozed = setOf(key(first)))).map { it.tags.single() }
        assertTrue(first in one)
        assertTrue((one - awake.toSet()).isNotEmpty())
        assertEquals(0, adapter.trendingRequests)

        val every = service.lanes(request(service).copy(snoozed = liked.mapTo(mutableSetOf(), ::key))).map { it.tags.single() }
        assertEquals(listOf("sky", "sea"), every.filterNot(liked::contains))
        assertEquals(liked.toSet(), every.filter(liked::contains).toSet())
    }

    @Test fun `snoozing an interest's partner tag leaves its other tag free to lead a lane (ADR 0347)`() = runTest {
        val likes = InMemoryLikesRepository().apply {
            repeat(4) { toggleLike(PROFILE, PostId(SourceKey.GELBOORU, "pair-$it"), listOf("cat", "smile")) }
        }
        val service = testForYouCoordinator(registryOf(FakeAdapter(SourceKey.GELBOORU)), likesRepository = likes)
        assertTrue(service.lanes(request(service)).any { it.tags.toSet() == setOf("cat", "smile") })

        val lanes = service.lanes(request(service).copy(snoozed = setOf(ForYouLaneDialKey.of(SourceKey.GELBOORU, "smile"))))

        assertTrue(lanes.any { it.tags == listOf("cat") })
    }

    @Test fun `a snoozed Codex lane stays planned so it wakes owning its query, and its interest twin is never planned (ADR 0347)`() = runTest {
        val service = testForYouCoordinator(registryOf(FakeAdapter(SourceKey.GELBOORU)), likesRepository = liked(SourceKey.GELBOORU, "cloud", "river"))
        val codex = CodexLaneSeed(PROFILE, "sky", "Skies", listOf(CodexLaneTag(SourceKey.GELBOORU, "cloud")))
        fun List<ForYouLane>.clouds() = filter { "cloud" in it.tags }.map { it.codexId }

        val snoozed = service.lanes(request(service).copy(codex = codex, snoozed = setOf(ForYouLaneDialKey.of(SourceKey.GELBOORU, "cloud"))))
        assertEquals(listOf<String?>("sky"), snoozed.clouds())
        assertTrue(snoozed.any { "river" in it.tags })
        assertEquals(listOf<String?>("sky"), service.lanes(request(service).copy(codex = codex)).clouds())
    }

    @Test fun `a faded interest adds one lane after the current ones, and one hidden, snoozed today or never kept changes nothing, not even a request (ADR 0348)`() = runTest {
        val asked = mutableListOf<String>()
        val store = object : TagSuggestionStore by NoOpTagSuggestionStore {
            override fun getCount(source: SourceKey, tag: String): Int? = null.also { asked += tag }
        }
        suspend fun lanes(faded: Int?, settings: AppSettings = AppSettings(), dials: (ForYouFeedRequest) -> ForYouFeedRequest = { it }): List<List<String>> {
            val affinity = faded?.let { fadedHistory(SourceKey.GELBOORU, "moth" to it) } ?: fadedHistory(SourceKey.GELBOORU)
            val service = testForYouCoordinator(registryOf(FakeAdapter(SourceKey.GELBOORU)), tagSuggestionStore = store, tagAffinity = affinity)
            asked.clear()
            return service.lanes(dials(request(service, settings))).map { it.tags }
        }
        val today = lanes(faded = null)
        val asksToday = asked.toList()

        assertEquals(today + listOf(listOf("moth")), lanes(faded = 10))
        assertEquals(asksToday, asked.filter { it != "moth" })

        val key = setOf(ForYouLaneDialKey.of(SourceKey.GELBOORU, "moth"))
        val hidden = AppSettings().let { it.copy(forYouBlacklistByProfile = mapOf(it.activeProfileId to listOf(ForYouBlacklistEntry(SourceKey.GELBOORU, listOf("moth"))))) }
        assertEquals(today, lanes(faded = 10, hidden))
        assertEquals(asksToday, asked)
        assertEquals(today, lanes(faded = 10) { it.copy(snoozed = key) })
        assertEquals(asksToday, asked)
    }

    @Test fun `of faded interests on several sources only the most kept one is rediscovered, and one known to have no posts gives way to the next (ADR 0348)`() = runTest {
        val affinity = fadedHistory(SourceKey.GELBOORU, "moth" to 10).merge(fadedHistory(SourceKey.DANBOORU, "fern" to 20, "reed" to 15))
        val registry = registryOf(FakeAdapter(SourceKey.GELBOORU), FakeAdapter(SourceKey.DANBOORU))
        suspend fun rediscovered(zero: Set<String>): List<Pair<SourceKey, String>> {
            val store = object : TagSuggestionStore by NoOpTagSuggestionStore {
                override fun getCount(source: SourceKey, tag: String): Int? = 0.takeIf { tag in zero }
            }
            val service = testForYouCoordinator(registry, tagSuggestionStore = store, tagAffinity = affinity)
            return service.lanes(request(service)).filter { it.tags.single() in setOf("moth", "fern", "reed") }.map { it.source to it.tags.single() }
        }

        assertEquals(listOf(SourceKey.DANBOORU to "fern"), rediscovered(zero = emptySet()))
        assertEquals(listOf(SourceKey.DANBOORU to "reed"), rediscovered(zero = setOf("fern")))
        assertEquals(listOf(SourceKey.GELBOORU to "moth"), rediscovered(zero = setOf("fern", "reed")))
    }

    @Test fun `a profile with nothing but the device's saved searches starts from trending lanes (ADR 0297)`() = runTest {
        val adapter = FakeAdapter(SourceKey.GELBOORU).apply { trendingCandidates = listOf(TagSuggestion("sky", "tag", null)) }
        val rivers = Query(QueryMode.Source(SourceKey.GELBOORU), listOf("river"), emptyList(), SortMode.NEWEST, null)
        val inputs = tagAffinityInputs(
            likes = emptyList(), libraryPosts = emptyList(), savedTags = emptyList(),
            savedSearches = listOf(SavedSearchEntry("s", "Rivers", RecentSearchEntry(rivers, "h", 0L), 0L)),
            statistics = LifetimeStatistics(), nowEpochMs = 0L,
        )
        val service = testForYouCoordinator(registryOf(adapter), tagAffinity = inputs)

        assertEquals(listOf(listOf("sky")), service.lanes(request(service)).map { it.tags })
    }

    @Test fun `a profile that only keeps Codex posts gets lanes from them, not trending`() = runTest {
        val adapter = FakeAdapter(SourceKey.GELBOORU).apply { trendingCandidates = listOf(TagSuggestion("sky", "tag", null)) }
        val codexOnly = TagAffinityInputs(keptInterest = mapOf("cloud" to 3.0), keptByTag = mapOf(SourceKey.GELBOORU to mapOf("cloud" to 3)),
            keptBySource = mapOf(SourceKey.GELBOORU to 3))
        val service = testForYouCoordinator(registryOf(adapter), tagAffinity = codexOnly)

        assertEquals(listOf(listOf("cloud")), service.lanes(request(service)).map { it.tags })
        assertEquals(0, adapter.trendingRequests)
    }

    @Test fun `a search that lapsed over two half-lives no longer seeds a lane (ADR 0249)`() = runTest {
        val searched = TagAffinityInputs(searched = mapOf("cloud" to 1.0), asOfEpochMs = 0L)
        val registry = registryOf(FakeAdapter(SourceKey.GELBOORU))
        val fresh = testForYouCoordinator(registry, tagAffinity = searched, clock = { 0L })
        val lapsed = testForYouCoordinator(registry, tagAffinity = searched, clock = { 200 * 86_400_000L })

        assertEquals(listOf(listOf("cloud")), fresh.lanes(request(fresh)).map { it.tags })
        assertTrue(lapsed.lanes(request(lapsed)).isEmpty())
    }

    @Test fun `a tag the source has no posts for gives up its slot, not its partner's`() = runTest {
        val likes = InMemoryLikesRepository().apply {
            listOf("a", "b").forEach { id -> toggleLike(PROFILE, PostId(SourceKey.GELBOORU, id), listOf("cloud", "river")) }
        }
        val store = object : TagSuggestionStore by NoOpTagSuggestionStore {
            override fun getCount(source: SourceKey, tag: String): Int? = 0.takeIf { tag == "cloud" }
        }
        val service = testForYouCoordinator(registryOf(FakeAdapter(SourceKey.GELBOORU)), likesRepository = likes, tagSuggestionStore = store)

        assertEquals(listOf(listOf("river")), service.lanes(request(service)).map { it.tags })
    }

    @Test fun `hidden tags drop their lanes and the media filter reaches each lane's query`() = runTest {
        val service = testForYouCoordinator(registryOf(FakeAdapter(SourceKey.GELBOORU)), likesRepository = liked(SourceKey.GELBOORU, "cloud", "river"))
        val hidden = AppSettings().let { it.copy(forYouBlacklistByProfile = mapOf(it.activeProfileId to listOf(ForYouBlacklistEntry(SourceKey.GELBOORU, listOf("cloud"))))) }

        val lanes = service.lanes(request(service, hidden).copy(media = ForYouMedia.Animated, sortMode = SortMode.POPULAR))

        assertTrue(lanes.isNotEmpty() && lanes.none { "cloud" in it.tags })
        val query = lanes.first().let { requireNotNull(it.cursor.queriesBySource[it.source]) }
        assertEquals(MediaFilter.ANIMATED, query.media)
        assertEquals(SortMode.POPULAR, query.sort)
    }

    @Test fun `Stills only asks every lane's query for any media (ADR 0249)`() = runTest {
        val service = testForYouCoordinator(registryOf(FakeAdapter(SourceKey.GELBOORU)), likesRepository = liked(SourceKey.GELBOORU, "cloud", "river"))

        val lanes = service.lanes(request(service).copy(media = ForYouMedia.Stills))

        assertTrue(lanes.isNotEmpty())
        assertTrue(lanes.all { requireNotNull(it.cursor.queriesBySource[it.source]).media == MediaFilter.ANY })
    }

    @Test fun `a Codex lane owns the query an interest lane would also run (ADR 0249)`() = runTest {
        val service = testForYouCoordinator(registryOf(FakeAdapter(SourceKey.GELBOORU)), likesRepository = liked(SourceKey.GELBOORU, "cloud", "river"))
        val codex = CodexLaneSeed(PROFILE, "fox", "Foxes", listOf(CodexLaneTag(SourceKey.GELBOORU, "Cloud")))

        val lanes = service.lanes(request(service).copy(codex = codex))

        val sameQuery = lanes.filter { lane -> lane.tags.map { it.lowercase() } == listOf("cloud") }
        assertEquals(listOf("fox"), sameQuery.map { it.codexId })
        assertTrue(lanes.any { it.tags == listOf("river") })
    }

    @Test fun `a profile without interests plans no lanes, and a lane's page loads its posts`() = runTest {
        val empty = testForYouCoordinator(registryOf(FakeAdapter(SourceKey.GELBOORU)))
        assertTrue(empty.lanes(request(empty)).isEmpty())

        val service = testForYouCoordinator(registryOf(FakeAdapter(SourceKey.GELBOORU)), likesRepository = liked(SourceKey.GELBOORU, "cloud"))
        val lane = service.lanes(request(service)).first()
        assertEquals(1, service.loadPage(lane.cursor, setOf(lane.source)).items.size)
    }

    @Test fun `a failed page reports its source and keeps the page for a retry`() = runTest {
        val adapter = FakeAdapter(SourceKey.GELBOORU)
        val service = testForYouCoordinator(registryOf(adapter), likesRepository = liked(SourceKey.GELBOORU, "cloud"))
        val lane = service.lanes(request(service)).first()
        adapter.failSearch = true

        val failed = service.loadPage(lane.cursor, setOf(lane.source))

        assertEquals(SourceRunState.FAILED, failed.statuses.single().state)
        val retry = lane.cursor.accept(failed, setOf(lane.source))
        assertTrue(lane.source in retry.pageTokens)
        adapter.failSearch = false
        assertFalse(service.loadPage(retry, setOf(lane.source)).items.isEmpty())
    }

    private fun request(service: ForYouCoordinator, settings: AppSettings = AppSettings()) =
        ForYouFeedRequest(settings, service.availableSources(settings), emptySet(), SortMode.NEWEST)

    private suspend fun liked(source: SourceKey, vararg tags: String): InMemoryLikesRepository = InMemoryLikesRepository().also { addLikes(it, source, *tags) }

    private suspend fun addLikes(likes: InMemoryLikesRepository, source: SourceKey, vararg tags: String) {
        tags.forEach { tag -> likes.toggleLike(PROFILE, PostId(source, "liked-$tag"), listOf(tag)) }
    }

    private fun registryOf(vararg adapters: SourceAdapter): SourceAdapterRegistry = FakeRegistry(adapters.toList())

    private class FakeAdapter(sourceKey: SourceKey, var failSearch: Boolean = false) : FakeSourceAdapter(sourceKey) {
        private val post = testPost(source = sourceKey, sourcePostId = "post", canonicalTags = listOf("favorite"), rawTags = listOf("favorite"))
        var lastSearchQuery: Query? = null
            private set
        val requestedPageTokens = mutableListOf<String?>()
        var trendingCandidates: List<TagSuggestion> = emptyList()
        val trendingRequests: Int get() = trendingLimits.size

        init {
            onSearch = { query, pageToken ->
                if (failSearch) error("$sourceKey failed")
                lastSearchQuery = query
                requestedPageTokens += pageToken
                val pagePost = post.copy(id = post.id.copy(sourcePostId = "${query.includeTags.joinToString("+")}-${pageToken ?: "first"}"))
                Page(items = listOf(pagePost), nextPageToken = if (pageToken == null) "next" else null)
            }
            onTrending = { trendingCandidates }
            onResolve = { id -> post.takeIf { candidate -> candidate.id == id } }
        }
    }

    private companion object {
        val PROFILE = AppSettings().activeProfileId
    }
}

private val CURRENT = listOf("cloud", "river", "stone", "tree", "leaf", "moss")

private fun fadedHistory(source: SourceKey, vararg faded: Pair<String, Int>): TagAffinityInputs {
    val kept = CURRENT.associateWith { 5 } + faded
    val recency = CURRENT.associateWith { 5.0 } + faded.map { it.first to 1.0 }
    return TagAffinityInputs(
        watchedByTag = mapOf(source to kept.mapValues { 2L }), watchedBySource = mapOf(source to 100L),
        keptByTag = mapOf(source to kept), keptBySource = mapOf(source to 60),
        keptInterest = recency,
        keptRecency = mapOf(source to recency),
    )
}

private fun TagAffinityInputs.merge(other: TagAffinityInputs) = copy(
    watchedByTag = watchedByTag + other.watchedByTag, watchedBySource = watchedBySource + other.watchedBySource,
    keptByTag = keptByTag + other.keptByTag, keptBySource = keptBySource + other.keptBySource, keptRecency = keptRecency + other.keptRecency,
    keptInterest = (keptInterest.keys + other.keptInterest.keys).associateWith { (keptInterest[it] ?: 0.0) + (other.keptInterest[it] ?: 0.0) },
)
