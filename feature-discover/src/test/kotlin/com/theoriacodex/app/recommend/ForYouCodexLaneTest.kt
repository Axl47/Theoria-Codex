package com.theoriacodex.app.recommend

import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.triage.TriageChoice
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.vision.PictureLikeness
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ForYouCodexLaneTest {
    private val lanes = FakeForYouEngine(listOf("a", "b"))
    private val engine = RememberingEngine(lanes)
    private val trails = FakeTrails()
    private val profile = AppSettings().activeProfileId
    private val codexLaneId = "codex:fox:${DECK_SOURCE.id}:x"

    private val main = UnconfinedTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(main)

    private val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @After fun tearDown() {
        writeScope.cancel()
        Dispatchers.resetMain()
    }

    private fun seed(vararg tags: String = arrayOf("x"), profileId: String = profile) =
        CodexLaneSeed(profileId, "fox", "Foxes", tags.map { CodexLaneTag(DECK_SOURCE, it) })

    private fun owner(likeness: PictureLikeness = PictureLikeness.None) =
        ForYouDeckViewModel(engine, deckWiring(writeScope, trails, likeness = likeness))

    private val ForYouDeckViewModel.posts get() = levels.value.last().feed.value.posts
    private val ForYouDeckViewModel.labels get() = state.value.lanes.map(ForYouLaneChoice::label)

    @Test fun `a launched Codex lane is named after the Codex and has its own id`() {
        lanes.pendingSeed = seed()
        val owner = owner().also { it.synchronize(deckEnvironment()) }

        assertEquals(listOf("Foxes", "a", "b"), owner.labels)
        assertEquals(codexLaneId, owner.state.value.lanes.first().laneId)
    }

    @Test fun `a Codex lane deals about three cards for each of a normal lane's`() {
        lanes.pendingSeed = seed()
        val owner = owner().also { it.synchronize(deckEnvironment(grid = true)) }

        val dealt = owner.posts.lanes().groupingBy { it }.eachCount()
        assertTrue(dealt.toString(), dealt.getValue("x") >= 2 * dealt.getValue("a"))
    }

    @Test fun `a deck built around a Codex lane is not stored as the remembered deck (ADR 0249)`() {
        lanes.pendingSeed = seed()
        owner().also { it.synchronize(deckEnvironment()) }

        assertEquals(0, engine.remembered)
    }

    @Test fun `the seed is taken once, and a seed for another profile stays pending for that profile (ADR 0249)`() {
        lanes.pendingSeed = seed(profileId = "someone else")
        val owner = owner().also { it.synchronize(deckEnvironment()) }

        assertEquals(listOf("a", "b"), owner.labels)
        assertEquals(seed(profileId = "someone else"), lanes.pendingSeed)

        lanes.pendingSeed = seed()
        owner.synchronize(deckEnvironment())
        owner.synchronize(deckEnvironment())
        assertEquals(listOf("Foxes", "a", "b"), owner.labels)
        assertEquals(1, lanes.planned.count { it.codex != null })
    }

    @Test fun `a launch while the Mix is up rebuilds it, survives filter changes and is cleared by Refresh`() {
        val owner = owner().also { it.synchronize(deckEnvironment()) }
        assertEquals(listOf("a", "b"), owner.labels)

        lanes.pendingSeed = seed()
        owner.synchronize(deckEnvironment())
        assertEquals(listOf("Foxes", "a", "b"), owner.labels)

        owner.synchronize(deckEnvironment(media = ForYouMedia.Animated))
        owner.synchronize(deckEnvironment(media = ForYouMedia.Stills))
        assertEquals(listOf("Foxes", "a", "b"), owner.labels)

        owner.rebuild()
        assertEquals(listOf("a", "b"), owner.labels)
        assertTrue(engine.remembered > 0)
    }

    @Test fun `switching profile clears the active seed`() {
        lanes.pendingSeed = seed()
        val owner = owner().also { it.synchronize(deckEnvironment()) }
        assertEquals("Foxes", owner.labels.first())

        owner.synchronize(deckEnvironment(AppSettings().copy(activeProfileId = "second")))

        assertEquals(listOf("a", "b"), owner.labels)
    }

    @Test fun `the newest launch is the lane set`() {
        lanes.pendingSeed = seed()
        val owner = owner().also { it.synchronize(deckEnvironment()) }

        lanes.pendingSeed = CodexLaneSeed(profile, "bear", "Bears", listOf(CodexLaneTag(DECK_SOURCE, "y")))
        owner.synchronize(deckEnvironment())

        assertEquals(listOf("Bears", "a", "b"), owner.labels)
    }

    @Test fun `Show less softens a Codex lane to a quarter of its weight, without a hidden tag`() {
        lanes.pendingSeed = seed()
        val owner = owner().also { it.synchronize(deckEnvironment()) }
        assertEquals(false, owner.state.value.lanes.first().softened)

        owner.showLess(codexLaneId)
        assertEquals(true, owner.state.value.lanes.first { it.laneId == codexLaneId }.softened)
        assertEquals(listOf("Foxes", "a", "b"), owner.labels)
    }

    @Test fun `the pill opens the tag trail named after the tag, not the Codex`() {
        lanes.pendingSeed = seed()
        trails.tag = listOf(testPost(DECK_SOURCE, "t-1"))
        val owner = owner().also { it.synchronize(deckEnvironment()) }

        owner.focusLane(codexLaneId)

        assertEquals(listOf("Mix", "x"), owner.levels.value.map(ForYouLevel::label))
    }

    @Test fun `a Codex lane's first page is ordered by picture likeness before it is dealt`() {
        lanes.pendingSeed = seed()
        val likeness = object : PictureLikeness by PictureLikeness.None {
            override suspend fun saveLikeness(posts: List<Post>, analyse: Boolean, codexIds: Set<String>): Map<String, List<Float>> =
                mapOf("fox" to listOf(if (posts.single().id.sourcePostId.endsWith("-3")) 0.95f else 0.80f))
        }
        val owner = owner(likeness).also { it.synchronize(deckEnvironment()) }

        assertEquals("x-0-3", owner.posts.first().id.sourcePostId)
    }

    @Test fun `the first cards are the Codex's however slow its picture ordering is, and later cards never move them (ADR 0249)`() {
        lanes.pendingSeed = seed("x", "y")
        val owner = owner(SharedModel(perPictureMs = 60_000)).also { it.synchronize(deckEnvironment()) }
        assertTrue(owner.posts.isEmpty())

        main.scheduler.advanceTimeBy(CODEX_HOLD_MS)

        val dealt = owner.posts
        assertEquals(listOf("x", "y"), dealt.lanes().distinct().take(2))
        val deck = owner.levels.value.last().deck
        repeat(6) { deck.state.value.current?.let { card -> deck.decide(TriageChoice.Skip, card.id) } }
        main.scheduler.advanceTimeBy(60_000)
        assertTrue(owner.posts.size > dealt.size)
        assertEquals(dealt, owner.posts.take(dealt.size))
    }

    @Test fun `a Codex page that arrives late in the hold still opens the deck (ADR 0249)`() {
        lanes.pendingSeed = seed()
        lanes.hold("x")
        val owner = owner(SharedModel(perPictureMs = 60_000)).also { it.synchronize(deckEnvironment()) }
        main.scheduler.advanceTimeBy(CODEX_HOLD_MS - 1)
        assertTrue(owner.posts.isEmpty())

        lanes.release("x")

        assertEquals("x", owner.posts.first().lane())
    }

    @Test fun `the pictures scored inside the hold still order the first cards (ADR 0249)`() {
        lanes.pendingSeed = seed()
        val owner = owner(SharedModel(perPictureMs = 700, best = "x-0-3")).also { it.synchronize(deckEnvironment()) }

        main.scheduler.advanceTimeBy(CODEX_HOLD_MS)

        assertEquals("x-0-3", owner.posts.first().id.sourcePostId)
    }

    private class SharedModel(private val perPictureMs: Long, private val best: String? = null) : PictureLikeness by PictureLikeness.None {
        private val model = Mutex()

        override suspend fun saveLikeness(posts: List<Post>, analyse: Boolean, codexIds: Set<String>): Map<String, List<Float>> =
            model.withLock {
                delay(perPictureMs)
                mapOf("fox" to listOf(if (posts.single().id.sourcePostId == best) 0.95f else 0.80f))
            }
    }

    @Test fun `the first cards wait for the launched Codex lane to open (ADR 0249)`() {
        lanes.pendingSeed = seed()
        lanes.hold("x")
        val owner = owner().also { it.synchronize(deckEnvironment()) }
        assertTrue(owner.posts.isEmpty())
        assertTrue(owner.levels.value.last().feed.value.loadingMore)

        lanes.release("x")

        assertEquals("x", owner.posts.first().lane())
    }

    @Test fun `the first cards wait for the launched Codex lane's picture checks (ADR 0249)`() {
        val pictures = FakePictureTags().apply { held = CompletableDeferred() }
        val owner = tagged(pictures)
        assertTrue(owner.posts.isEmpty())
        assertTrue(owner.levels.value.last().feed.value.loadingMore)

        pictures.release()

        assertEquals("x", owner.posts.first().lane())
    }

    @Test fun `Codex lanes whose pictures cannot be looked at do not hold the deck back (ADR 0249)`() {
        val owner = tagged(FakePictureTags().apply { blind = true }, tags = listOf("x", "y"))

        assertEquals(listOf(RICH), owner.posts.lanes().distinct())
    }

    @Test fun `a Codex lane's slow picture checks hold the first cards for a few seconds at most (ADR 0249)`() {
        val owner = tagged(FakePictureTags().apply { held = CompletableDeferred() }, tags = listOf("x", "y"))
        main.scheduler.advanceTimeBy(CODEX_HOLD_MS - 1)
        assertTrue(owner.posts.isEmpty())

        main.scheduler.advanceTimeBy(2)

        assertEquals(listOf(RICH), owner.posts.lanes().distinct())
    }

    @Test fun `slow picture ordering leaves time inside the hold for a picture check (ADR 0249)`() {
        val pictures = FakePictureTags().apply { held = CompletableDeferred() }
        val owner = tagged(pictures, likeness = SharedModel(perPictureMs = 60_000))
        main.scheduler.advanceTimeBy(CODEX_HOLD_MS - 500)
        assertTrue(owner.posts.isEmpty())

        pictures.release()

        assertEquals("x", owner.posts.first().lane())
    }

    private fun tagged(
        pictures: FakePictureTags,
        tags: List<String> = listOf("x"),
        likeness: PictureLikeness = PictureLikeness.None,
    ): ForYouDeckViewModel {
        val rich = FakeForYouEngine(listOf(RICH)).apply { pendingSeed = seed(*tags.toTypedArray()) }
        return ForYouDeckViewModel(RememberingEngine(rich), deckWiring(writeScope, trails, pictures = pictures, likeness = likeness))
            .also { it.synchronize(deckEnvironment(hiding("hidden"))) }
    }

    @Test fun `a Codex lane that fails to open does not hold the deck back`() {
        lanes.pendingSeed = seed()
        lanes.failing += "x"
        val owner = owner().also { it.synchronize(deckEnvironment()) }

        assertEquals(listOf("a", "b"), owner.posts.lanes().distinct())
    }

    @Test fun `a Codex launched while For You is already up is taken without another synchronize, and a seed for another profile is left alone (ADR 0249)`() {
        val owner = owner().also { it.synchronize(deckEnvironment()) }
        assertEquals(listOf("a", "b"), owner.labels)

        lanes.pendingSeed = seed(profileId = "someone else")
        assertEquals(listOf("a", "b"), owner.labels)
        assertEquals(seed(profileId = "someone else"), lanes.pendingSeed)

        lanes.pendingSeed = seed()
        assertEquals(listOf("Foxes", "a", "b"), owner.labels)
        assertNull(lanes.pendingSeed)
    }

    @Test fun `two lanes of one Codex on one source tell their chips apart by tag, and the pill opens the tag with spaces`() {
        lanes.pendingSeed = CodexLaneSeed(profile, "fox", "Foxes", listOf(CodexLaneTag(DECK_SOURCE, "red_fox"), CodexLaneTag(DECK_SOURCE, "snow")))
        trails.tag = listOf(testPost(DECK_SOURCE, "t-1"))
        val owner = owner().also { it.synchronize(deckEnvironment()) }

        assertEquals(listOf("Foxes · red fox", "Foxes · snow", "a", "b"), owner.labels)

        owner.focusLane("codex:fox:${DECK_SOURCE.id}:red_fox")

        assertEquals(listOf("Mix", "red fox"), owner.levels.value.map(ForYouLevel::label))
    }

    @Test fun `a page ordered while its tag gets hidden is not accepted with that tag's posts (ADR 0249)`() {
        lanes.pendingSeed = seed()
        val gate = CompletableDeferred<Unit>()
        val likeness = object : PictureLikeness by PictureLikeness.None {
            override suspend fun saveLikeness(posts: List<Post>, analyse: Boolean, codexIds: Set<String>): Map<String, List<Float>> {
                gate.await()
                return emptyMap()
            }
        }
        val owner = owner(likeness).also { it.synchronize(deckEnvironment()) }

        owner.synchronize(deckEnvironment(hiding("x")))
        gate.complete(Unit)
        owner.synchronize(deckEnvironment())
        val deck = owner.levels.value.last().deck
        repeat(10) { deck.state.value.current?.let { card -> deck.decide(TriageChoice.Skip, card.id) } }

        assertTrue(owner.posts.any { it.lane() == "x" })
        assertTrue(owner.posts.none { it.id.sourcePostId.startsWith("x-0-") })
    }

    private class RememberingEngine(private val lanes: FakeForYouEngine) : ForYouRouteEngine by lanes {
        var remembered = 0

        override suspend fun rememberDeck(request: ForYouFeedRequest, posts: List<Post>) {
            remembered++
        }
    }
}
