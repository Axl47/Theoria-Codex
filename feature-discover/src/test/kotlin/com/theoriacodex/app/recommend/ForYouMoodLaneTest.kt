package com.theoriacodex.app.recommend

import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.ForYouBlacklistEntry
import com.theoriacodex.domain.adapter.TagCount
import com.theoriacodex.domain.adapter.TagKind
import com.theoriacodex.domain.adapter.TypedTagCountLookupSourceAdapter
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.testing.FakeRegistry
import com.theoriacodex.domain.testing.FakeSourceAdapter
import com.theoriacodex.domain.vision.DescriptionSearch
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ForYouMoodLaneTest {
    private val main = UnconfinedTestDispatcher()
    private val writeScope = CoroutineScope(SupervisorJob() + main)
    private val profile = AppSettings().activeProfileId
    private val engine = FakeForYouEngine(listOf("a", "b"))

    @Before fun setUp() = Dispatchers.setMain(main)

    @After fun tearDown() {
        writeScope.cancel()
        Dispatchers.resetMain()
    }

    private suspend fun found(sentence: String) = lookup(FakeLookup(DECK_SOURCE, mapOf("rain" to 5_000, "city" to 4_000))).let { MoodTags(it, main).find(request(it), sentence, emptySet()) }

    private fun owner(descriptions: DescriptionSearch = DescriptionSearch.None): ForYouDeckViewModel {
        engine.mood = { sentence, _ -> found(sentence) }
        return ForYouDeckViewModel(engine, deckWiring(writeScope, descriptions = descriptions)).also { it.synchronize(deckEnvironment()) }
    }

    private val ForYouDeckViewModel.posts get() = levels.value.last().feed.value.posts
    private val ForYouDeckViewModel.moodLanes get() = state.value.lanes.filter(ForYouLaneChoice::mood)

    @Test fun `a mood joins the Mix under its own words, survives filters and is forgotten on Refresh`() = runTest(main) {
        val owner = owner()
        owner.moods.deal("rainy city")

        assertEquals(listOf("rainy city", "rainy city"), owner.moodLanes.map(ForYouLaneChoice::label))
        assertEquals("city+rain", owner.posts.first().lane())
        assertTrue(owner.posts.lanes().any { it == "a" || it == "b" })
        assertEquals(listOf("city", "rain"), owner.state.value.mood.tags)

        owner.synchronize(deckEnvironment(media = ForYouMedia.Stills))
        assertEquals("rainy city", owner.state.value.mood.sentence)

        owner.rebuild()
        assertNull(owner.state.value.mood.sentence)
        assertEquals(emptyList<ForYouLaneChoice>(), owner.moodLanes)
    }

    @Test fun `a mood nothing matches leaves the deck alone`() = runTest(main) {
        val owner = owner()
        val before = owner.levels.value.last()

        assertSame(MoodLookup.NoTags, owner.moods.deal("melancholy"))
        assertSame(before, owner.levels.value.last())
        assertNull(owner.state.value.mood.sentence)
    }

    @Test fun `Show less softens every search of the mood and leaves no dial behind`() = runTest(main) {
        val owner = owner()
        owner.moods.deal("rainy city")
        owner.showLess(owner.moodLanes.first().laneId)
        assertTrue(owner.moodLanes.all(ForYouLaneChoice::softened))

        owner.moods.deal("rainy city")
        assertTrue(owner.moodLanes.none(ForYouLaneChoice::softened))
    }

    @Test fun `changing sources asks them for the same mood before dealing, and removes it when they do not match`() = runTest(main) {
        val owner = owner()
        owner.moods.deal("rainy city")
        owner.showLess(owner.moodLanes.first().laneId)
        val builds = engine.builds
        engine.sources = listOf(DECK_SOURCE, SourceKey.DANBOORU)
        owner.synchronize(deckEnvironment())
        assertEquals("rainy city", owner.state.value.mood.sentence)
        assertTrue(owner.moodLanes.all(ForYouLaneChoice::softened))
        assertEquals(builds + 1, engine.builds)

        engine.mood = { _, _ -> MoodLookup.NoTags }
        engine.sources = listOf(DECK_SOURCE)
        owner.synchronize(deckEnvironment())
        assertNull(owner.state.value.mood.sentence)
        assertEquals(listOf("a", "b"), owner.state.value.lanes.map(ForYouLaneChoice::label))
    }

    @Test fun `hiding a word stops the mood's searches that use it`() = runTest(main) {
        val owner = owner()
        owner.moods.deal("rainy city")

        owner.synchronize(deckEnvironment(hiding("rain")))

        assertEquals(1, owner.moodLanes.size)
    }

    @Test fun `pictures order the mood, and a slow model never holds the first card past the limit`() = runTest(main) {
        val quick = owner(Fitting { post -> if (post.id.sourcePostId.endsWith("-3")) 0.9f else 0.1f })
        quick.moods.deal("rainy city")
        assertEquals("city+rain-0-3", quick.posts.first().id.sourcePostId)

        val slow = owner(Fitting { awaitCancellation() })
        slow.moods.deal("rainy city")
        assertTrue(slow.posts.isEmpty())
        delay(CODEX_HOLD_MS)
        assertEquals("city+rain", slow.posts.first().lane())
    }

    @Test fun `the first search ready opens the deck, and the rest are still ordered behind it`() = runTest(main) {
        val owner = owner(Fitting { post -> if (post.lane() == "city") delay(CODEX_HOLD_MS); if (post.id.sourcePostId.endsWith("-3")) 0.9f else 0.1f })
        owner.moods.deal("rainy city")
        assertEquals("city+rain-0-3", owner.posts.first().id.sourcePostId)

        delay(CODEX_HOLD_MS)
        owner.levels.value.last().loadNextPage()
        assertEquals("city-0-3", owner.posts.first { it.lane() == "city" }.id.sourcePostId)
    }

    @Test fun `the two sources that know the most of the sentence are searched, without hidden, dropped or non-content words`() = runTest(main) {
        val registry = lookup(
            FakeLookup(SourceKey.GELBOORU, mapOf("rain" to 5_000)),
            FakeLookup(SourceKey.DANBOORU, mapOf("rain" to 5_000, "city" to 4_000, "night" to 9_000)),
            FakeLookup(SourceKey.AIBOORU, mapOf("rain" to 50, "city" to 40, "night" to 70), artist = "night"),
        )
        val settings = AppSettings().copy(forYouBlacklistByProfile = mapOf(profile to listOf(ForYouBlacklistEntry(SourceKey.DANBOORU, listOf("night")))))

        val seed = (MoodTags(registry, main).find(request(registry, settings), "rainy city at night", emptySet()) as MoodLookup.Found).seed
        assertEquals(setOf(SourceKey.DANBOORU, SourceKey.AIBOORU), seed.lanes.map(CodexLaneTag::source).toSet())
        assertEquals(listOf(listOf("city", "rain"), listOf("city")), seed.lanes.filter { it.source == SourceKey.AIBOORU }.map(CodexLaneTag::tags))

        val dropped = MoodTags(registry, main).find(request(registry), "rainy city at night", setOf("night", "city")) as MoodLookup.Found
        assertEquals(listOf(listOf("rain")), dropped.seed.lanes.map(CodexLaneTag::tags).distinct())
    }

    @Test fun `a source that fails or answers late leaves the rest, and only silence everywhere is unreachable`() = runTest(main) {
        val down = FakeLookup(SourceKey.DANBOORU, emptyMap()) { throw IOException("down") }
        val late = FakeLookup(SourceKey.GELBOORU, mapOf("rain" to 5_000)) { awaitCancellation() }

        suspend fun find(vararg lookups: FakeLookup) = lookup(*lookups).let { MoodTags(it, main).find(request(it), "rain", emptySet()) }
        assertTrue(find(down, late) is MoodLookup.Found)
        assertSame(MoodLookup.Unreachable, find(down))
        assertSame(MoodLookup.NoTags, find(down, FakeLookup(SourceKey.GELBOORU, emptyMap())))
    }

    private fun request(registry: FakeRegistry, settings: AppSettings = AppSettings()) =
        ForYouFeedRequest(settings, registry.availableSources().toList(), emptySet(), SortMode.NEWEST)

    private fun lookup(vararg lookups: FakeLookup) = FakeRegistry(*lookups)

    private class Fitting(private val score: suspend (Post) -> Float?) : DescriptionSearch by DescriptionSearch.None {
        override val ready = MutableStateFlow(true)
        override suspend fun fit(phrase: String, post: Post): Float? = score(post)
    }

    private class FakeLookup(
        source: SourceKey,
        private val counts: Map<String, Int>,
        private val artist: String? = null,
        private val then: suspend () -> Unit = {},
    ) : FakeSourceAdapter(source), TypedTagCountLookupSourceAdapter {
        override suspend fun fetchTagCounts(tags: List<String>) = error("moods ask for kinds")

        override suspend fun fetchTagCountsWithKinds(tags: List<String>, onCounts: (Map<String, TagCount>) -> Unit) {
            onCounts(counts.filterKeys(tags::contains).mapValues { (tag, count) -> TagCount(count, if (tag == artist) TagKind.ARTIST else TagKind.GENERAL) })
            then()
        }
    }
}
