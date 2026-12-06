package com.theoriacodex.app.recommend

import com.theoriacodex.app.feed.FeedCursor
import com.theoriacodex.app.triage.TriageChoice
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.ForYouLaneDialKey
import com.theoriacodex.data.repository.ForYouLaneDials
import com.theoriacodex.data.repository.ForYouLaneDialsRepository
import com.theoriacodex.data.repository.InMemoryForYouLaneDialsRepository
import com.theoriacodex.data.repository.InMemoryForYouVerdictRepository
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.orchestration.UnifiedSearchResult
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

internal val NOON: Long = LocalDate.of(2026, 12, 6).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
internal val NEXT_MIDNIGHT: Long = LocalDate.of(2026, 12, 7).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
internal val DIAL_PROFILE = AppSettings().activeProfileId

internal fun dialKey(tag: String) = ForYouLaneDialKey.of(DECK_SOURCE, tag)

internal fun Post.lane(): String = id.sourcePostId.substringBefore('-')

internal class FlakyDials(private val inner: ForYouLaneDialsRepository) : ForYouLaneDialsRepository by inner {
    var failing = false
    var gate: CompletableDeferred<Unit>? = null

    override fun observe(profileId: String): Flow<ForYouLaneDials> = flow {
        gate?.await()
        emitAll(inner.observe(profileId))
    }

    override suspend fun update(profileId: String, transform: (ForYouLaneDials) -> ForYouLaneDials) {
        if (failing) {
            failing = false
            throw IOException("disk full")
        }
        inner.update(profileId, transform)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ForYouLaneControlsTest {
    private val engine = FakeForYouEngine(listOf("a", "b", "c"))
    private val actions = FakeDeckActions()
    private val verdicts = InMemoryForYouVerdictRepository()
    private var now = NOON
    private val dials = FlakyDials(InMemoryForYouLaneDialsRepository { now })

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    private val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @After fun tearDown() {
        writeScope.cancel()
        Dispatchers.resetMain()
    }

    private fun owner(environment: ForYouEnvironment = deckEnvironment(), engine: ForYouRouteEngine = this.engine) =
        ForYouDeckViewModel(engine, deckWiring(writeScope, actions = actions, verdicts = verdicts, clock = { now }, dials = dials))
            .also { it.synchronize(environment) }

    private val ForYouDeckViewModel.top get() = levels.value.last()
    private val ForYouDeckViewModel.posts get() = top.feed.value.posts
    private val ForYouDeckViewModel.deck get() = top.deck.state.value
    private val ForYouDeckViewModel.current get() = checkNotNull(deck.current)
    private val ForYouDeckViewModel.labels get() = state.value.lanes.map(ForYouLaneChoice::label)

    private fun ForYouDeckViewModel.skip(count: Int) = repeat(count) { top.deck.decide(TriageChoice.Skip, current.id) }

    private fun ForYouDeckViewModel.softened(label: String) = state.value.lanes.single { it.label == label }.softened

    private suspend fun skipped() = verdicts.skippedBetween(DIAL_PROFILE, 0, Long.MAX_VALUE, 100).map { it.sourcePostId }.toSet()

    @Test fun `a snoozed lane, its upcoming cards and its feed posts leave without a verdict or a hidden tag, and other lanes' posts with its tag stay (ADR 0248)`() = runTest {
        val tagged = object : ForYouRouteEngine by engine {
            override suspend fun loadPage(continuation: FeedCursor, sources: Set<SourceKey>): UnifiedSearchResult =
                engine.loadPage(continuation, sources).let { page ->
                    page.copy(items = page.items.map { if (it.lane() == "c") it.copy(canonicalTags = it.canonicalTags + "b") else it })
                }
        }
        val owner = owner(engine = tagged)
        owner.skip(1)
        assertEquals("b", owner.current.lane())

        owner.snooze(laneId("b"))

        assertEquals(listOf("a", "c"), owner.labels)
        assertEquals("c", owner.current.lane())
        assertNotEquals("b", owner.deck.next?.lane())
        assertTrue(owner.posts.none { it.lane() == "b" })
        assertTrue(owner.viewerFeed.results.none { it.lane() == "b" })
        assertTrue(owner.posts.any { it.lane() == "c" && "b" in it.canonicalTags })
        owner.skip(6)
        assertTrue(owner.posts.none { it.lane() == "b" })
        assertEquals(7, skipped().size)
        assertTrue(skipped().none { it.startsWith("b-") })
        assertTrue(actions.hidden.isEmpty())
    }

    @Test fun `Undo of a verdict on a snoozed lane's card takes the verdict back without showing the card`() = runTest {
        val owner = owner()
        owner.skip(2)
        assertEquals("c-0-0", owner.current.id.sourcePostId)
        owner.snooze(laneId("b"))

        owner.top.deck.undo()

        assertEquals("c-0-0", owner.current.id.sourcePostId)
        assertEquals(setOf("a-0-0"), skipped())
    }

    @Test fun `a lane snoozed while its first page loads stays out when the page lands`() {
        engine.hold("b")
        val owner = owner()
        owner.snooze(laneId("b"))
        engine.release("b")

        assertEquals(listOf("a", "c"), owner.labels)
        owner.skip(6)
        assertTrue(owner.posts.none { it.lane() == "b" })
        assertEquals(1, engine.builds)
    }

    @Test fun `unhiding a snoozed lane's tag does not wake it, and Reset wakes it while Show less stays`() = runTest {
        val owner = owner()
        owner.showLess(laneId("a"))
        owner.snooze(laneId("b"))
        owner.synchronize(deckEnvironment(hiding("b")))
        owner.synchronize(deckEnvironment())
        assertEquals(listOf("a", "c"), owner.labels)

        owner.warmLanes()

        assertEquals(listOf("a", "b", "c"), owner.labels)
        assertTrue(owner.softened("a"))
        assertEquals(ForYouLaneDials(showLess = setOf(dialKey("a"))), dials.observe(DIAL_PROFILE).first())
    }

    @Test fun `a lane snoozed before the Mix was planned is left out of the plan and Reset plans it back in`() = runTest {
        dials.update(DIAL_PROFILE) { it.copy(snoozedUntil = mapOf(dialKey("b") to NEXT_MIDNIGHT)) }
        val owner = owner()
        assertEquals(setOf(dialKey("b")), engine.planned.single().snoozed)
        assertEquals(listOf("a", "c"), owner.labels)

        owner.warmLanes()

        assertEquals(listOf("a", "c", "b"), owner.labels)
        assertEquals(2, engine.builds)
    }

    @Test fun `a snooze lasts until the next local midnight and then the next plan brings the lane back`() = runTest {
        val owner = owner()
        owner.snooze(laneId("b"))
        assertEquals(mapOf(dialKey("b") to NEXT_MIDNIGHT), dials.observe(DIAL_PROFILE).first().snoozedUntil)

        now = NEXT_MIDNIGHT - 1
        owner.rebuild()
        assertEquals(listOf("a", "c"), owner.labels)

        now = NEXT_MIDNIGHT
        owner.rebuild()
        assertEquals(listOf("a", "b", "c"), owner.labels)
    }

    @Test fun `snoozing every lane settles No recommendations with an empty feed until Reset`() {
        engine.tags = listOf("a")
        val owner = owner()
        owner.snooze(laneId("a"))

        assertEquals(ForYouMixState.NoLanes, owner.state.value.mix)
        assertTrue(owner.posts.isEmpty())
        assertFalse(owner.top.feed.value.canLoadMore || owner.top.feed.value.loadingMore)
        assertNull(owner.deck.current)

        owner.warmLanes()
        assertEquals(ForYouMixState.Dealing, owner.state.value.mix)
        assertEquals("a", owner.current.lane())
    }

    @Test fun `a plan with every lane snoozed is No recommendations, and Reset builds the Mix`() = runTest {
        engine.tags = listOf("a")
        dials.update(DIAL_PROFILE) { it.copy(snoozedUntil = mapOf(dialKey("a") to NEXT_MIDNIGHT)) }
        val owner = owner()
        assertEquals(ForYouMixState.NoLanes, owner.state.value.mix)

        owner.warmLanes()
        assertEquals(ForYouMixState.Dealing, owner.state.value.mix)
        assertEquals(listOf("a"), owner.labels)
    }

    @Test fun `a cold launch does not paint the remembered deck while a snooze is active, waiting for the dials first`() = runTest {
        dials.update(DIAL_PROFILE) { it.copy(snoozedUntil = mapOf(dialKey("b") to NEXT_MIDNIGHT)) }
        engine.lastDeck = List(3) { lanePost("b", 9, it) }
        dials.gate = CompletableDeferred()
        val owner = owner()
        assertTrue(owner.posts.isEmpty())

        checkNotNull(dials.gate).complete(Unit)
        assertTrue(owner.posts.isNotEmpty())
        assertTrue(owner.posts.none { it.lane() == "b" })
    }

    @Test fun `Show less sticks through a like, Reset, Undo and a relaunch, and Show more ends it (ADR 0248)`() {
        val owner = owner()
        owner.showLess(laneId("a"))
        assertTrue(owner.softened("a"))
        assertFalse(owner.softened("b"))

        owner.top.deck.decide(TriageChoice.Like, owner.current.id)
        owner.warmLanes()
        owner.top.deck.undo()
        assertTrue(owner.softened("a"))

        val relaunched = owner()
        assertTrue(relaunched.softened("a"))
        val menu = forYouLaneActions(relaunched.state.value.lanes.first(), relaunched)
        assertEquals(listOf("Show more of this", "Snooze for today"), menu.map { it.label })
        menu.first().run()
        assertFalse(relaunched.softened("a"))
        assertTrue(actions.hidden.isEmpty())
    }

    @Test fun `Show more restores a lane softened through a tag it now holds as a partner`() = runTest {
        engine.tags = listOf("x+a", "c")
        dials.update(DIAL_PROFILE) { it.copy(showLess = setOf(dialKey("a"))) }
        val owner = owner()
        assertTrue(owner.softened("x + a"))
        assertFalse(owner.softened("c"))

        forYouLaneActions(owner.state.value.lanes.first(), owner).single { it.label == "Show more of this" }.run()

        assertFalse(owner.softened("x + a"))
        assertEquals(ForYouLaneDials(), dials.observe(DIAL_PROFILE).first())
    }

    @Test fun `a dial that cannot be saved says so and changes nothing`() = runTest {
        dials.failing = true
        val owner = owner()
        owner.snooze(laneId("b"))

        assertEquals("Couldn't save", owner.messages.first())
        assertEquals(listOf("a", "b", "c"), owner.labels)
        assertEquals("b-0-0", owner.posts[1].id.sourcePostId)
    }
}
