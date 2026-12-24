package com.theoriacodex.app.recommend

import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.triage.TriageChoice
import com.theoriacodex.app.ui.navigation.TrailRequest
import com.theoriacodex.data.repository.ForYouLaneDialKey
import com.theoriacodex.data.repository.ForYouLaneDials
import com.theoriacodex.data.repository.ForYouLaneDialsRepository
import com.theoriacodex.data.repository.InMemoryForYouLaneDialsRepository
import com.theoriacodex.data.repository.InMemoryForYouVerdictRepository
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

internal class GatedDials(private val inner: ForYouLaneDialsRepository = InMemoryForYouLaneDialsRepository()) :
    ForYouLaneDialsRepository by inner {
    var gate: CompletableDeferred<Unit>? = null

    override suspend fun update(profileId: String, transform: (ForYouLaneDials) -> ForYouLaneDials) {
        gate?.await()
        inner.update(profileId, transform)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ForYouLaneSnoozeTest {
    private val engine = FakeForYouEngine(listOf("a", "b", "c"))
    private val trails = FakeTrails()
    private val actions = FakeDeckActions()
    private val dials = GatedDials()
    private val verdicts = InMemoryForYouVerdictRepository()
    private val day = LocalDate.of(2026, 12, 18)
    private var now = at(day, LocalTime.NOON)

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    private val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @After fun tearDown() {
        writeScope.cancel()
        Dispatchers.resetMain()
    }

    private fun at(date: LocalDate, time: LocalTime): Long = date.atTime(time).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun owner(environment: ForYouEnvironment = deckEnvironment()) =
        ForYouDeckViewModel(engine, deckWiring(writeScope, trails = trails, actions = actions, verdicts = verdicts, dials = dials, clock = { now }))
            .also { it.synchronize(environment) }

    private val ForYouDeckViewModel.top get() = levels.value.last()
    private val ForYouDeckViewModel.posts get() = top.feed.value.posts
    private val ForYouDeckViewModel.deck get() = top.deck.state.value
    private val ForYouDeckViewModel.current get() = checkNotNull(deck.current)
    private val ForYouDeckViewModel.labels get() = state.value.lanes.map(ForYouLaneChoice::label)

    private fun ForYouDeckViewModel.skip(count: Int) = repeat(count) { deck.current?.let { top.deck.decide(TriageChoice.Skip, it.id) } }

    private fun ForYouDeckViewModel.undecided(): List<PostId> =
        generateSequence(deck.index) { deck.shownFrom(it + 1) }.takeWhile { it < deck.posts.size }.map { deck.posts[it].id }.toList()

    private fun ForYouDeckViewModel.assertDeckGridAndViewerAgree() {
        val decided = deck.posts.take(deck.index).map(Post::id).toSet()
        assertEquals(undecided(), posts.map(Post::id).filterNot(decided::contains))
        assertEquals(posts, viewerFeed.results)
    }

    @Test fun `a snooze stops a lane's deals and its chip, and leaves every dealt card where it was (ADR 0347)`() {
        val owner = owner()
        val dealt = owner.deck.posts
        val current = owner.current.id
        val feed = owner.posts

        forYouLaneActions(owner.state.value.lanes.first(), owner).single { it.label == "Snooze for today" }.run()

        assertEquals(listOf("b", "c"), owner.labels)
        assertEquals(dealt, owner.deck.posts)
        assertEquals(current, owner.current.id)
        assertEquals(feed, owner.posts)
        assertTrue(actions.hid.isEmpty())
        owner.skip(dealt.size + 12)
        assertFalse("a" in owner.posts.drop(feed.size).lanes())
    }

    @Test fun `a snooze that lands while Reset plans, in either order, ends with the lane out of the deal (ADR 0347)`() {
        for (planFirst in listOf(true, false)) {
            val owner = owner()
            dials.gate = CompletableDeferred()
            owner.snooze(laneId("a"))
            engine.planGate = CompletableDeferred()
            owner.startOver()
            val (first, second) = if (planFirst) engine.planGate to dials.gate else dials.gate to engine.planGate
            first?.complete(Unit)
            second?.complete(Unit)
            engine.planGate = null
            dials.gate = null

            assertEquals("plan first $planFirst", listOf("b", "c"), owner.labels)
            assertFalse(owner.posts.isEmpty())
            if (!planFirst) assertFalse("a" in owner.posts.lanes())
            now += DAY
        }
    }

    @Test fun `with every interest snoozed, during Reset or live, the Mix deals trending lanes instead of ending (ADR 0347)`() {
        engine.tags = listOf("a")
        engine.trending = listOf("t")
        val live = owner()
        val dealt = live.deck.posts
        live.snooze(laneId("a"))
        assertEquals(listOf("t"), live.labels)
        assertEquals(dealt, live.deck.posts.take(dealt.size))
        live.skip(dealt.size + 4)
        assertTrue("t" in live.posts.lanes())
        assertNotEquals(ForYouMixState.NoLanes, live.state.value.mix)

        now += DAY
        val reset = owner()
        dials.gate = CompletableDeferred()
        reset.snooze(laneId("a"))
        engine.planGate = CompletableDeferred()
        reset.startOver()
        dials.gate?.complete(Unit)
        engine.planGate?.complete(Unit)
        assertEquals(listOf("t"), reset.labels)
        assertTrue(reset.posts.isNotEmpty() && reset.posts.lanes().all { it == "t" })
    }

    @Test fun `a snoozed current card stays, and after a hidden tag, Reset and unhide the deck, grid and Viewer agree (ADR 0347)`() {
        engine.tags = listOf(RICH, "b")
        val owner = owner()
        while (owner.current.lane() != RICH) owner.skip(1)
        owner.snooze(laneId(RICH))
        assertEquals(RICH, owner.current.lane())
        owner.assertDeckGridAndViewerAgree()

        owner.synchronize(deckEnvironment(hiding("word 1")))
        assertFalse(RICH in owner.posts.lanes())
        owner.assertDeckGridAndViewerAgree()
        owner.startOver()
        owner.synchronize(deckEnvironment(grid = true))
        owner.skip(3)

        assertEquals(listOf("b"), owner.labels)
        assertFalse(RICH in owner.posts.lanes())
        owner.assertDeckGridAndViewerAgree()
        owner.synchronize(deckEnvironment())
        owner.assertDeckGridAndViewerAgree()
    }

    @Test fun `a card decided on a trail while its lane sleeps stays decided after waking, and a page landing after the snooze is never dealt (ADR 0347)`() {
        engine.hold("a")
        val owner = owner()
        owner.snooze(laneId("a"))
        engine.release("a")
        owner.skip(12)
        assertFalse("a" in owner.posts.lanes())

        val asleep = lanePost("a", 0, 0)
        trails.tag = listOf(asleep, testPost(DECK_SOURCE, "t-1"))
        owner.fork(TrailRequest.Tag("sea", DECK_SOURCE, context = null, from = owner.current))
        while (owner.deck.current?.id != asleep.id) owner.skip(1)
        owner.skip(1)
        owner.popTo(0)

        now = at(day.plusDays(1), LocalTime.of(0, 5))
        owner.skip(16)
        assertEquals(listOf("a", "b", "c"), owner.labels)
        assertTrue("a" in owner.posts.lanes())
        assertFalse(asleep.id in owner.posts.map(Post::id))
    }

    @Test fun `a snooze wakes after midnight by the wall clock and also when the clock is set back (ADR 0347)`() {
        now = at(day, LocalTime.of(23, 59))
        val owner = owner()
        owner.snooze(laneId("a"))
        owner.startOver()
        assertEquals(listOf("b", "c"), owner.labels)
        assertEquals(listOf("b", "c"), owner().labels)

        now = at(day.plusDays(1), LocalTime.of(0, 1))
        owner.skip(8)
        assertEquals(listOf("b", "c", "a"), owner.labels)
        assertTrue("a" in owner.posts.lanes().takeLast(4))
        assertEquals(emptySet<ForYouLaneDialKey>(), owner.state.value.snoozed)

        now = at(day, LocalTime.NOON)
        val back = owner()
        assertEquals(listOf("b", "c"), back.labels)
        now = at(day.minusDays(1), LocalTime.NOON)
        back.skip(8)
        assertEquals(listOf("b", "c", "a"), back.labels)
        assertTrue("a" in back.posts.lanes().takeLast(4))
    }

    @Test fun `a top-up that fails shows a failed page, and Retry once the lane wakes deals it again (ADR 0347)`() {
        engine.tags = listOf("a")
        engine.trending = listOf("t")
        val owner = owner()
        engine.failLanes = true
        owner.snooze(laneId("a"))
        owner.skip(owner.deck.posts.size)
        assertTrue(owner.top.feed.value.pageFailed)
        val dealt = owner.posts.size

        engine.failLanes = false
        now += DAY
        owner.top.deck.retryPage()

        assertFalse(owner.top.feed.value.pageFailed)
        assertEquals(listOf("a"), owner.labels)
        assertTrue(owner.posts.size > dealt)
    }

    @Test fun `with every lane asleep For You plans again once the day has passed (ADR 0347)`() {
        engine.tags = listOf("a")
        val owner = owner()
        owner.snooze(laneId("a"))
        owner.startOver()
        assertEquals(ForYouMixState.NoLanes, owner.state.value.mix)

        owner.synchronize(deckEnvironment())
        assertEquals(ForYouMixState.NoLanes, owner.state.value.mix)

        now += DAY
        owner.synchronize(deckEnvironment())
        assertEquals(listOf("a"), owner.labels)
        assertTrue(owner.posts.isNotEmpty())
    }

    @Test fun `waking a lane puts it back into a live Mix, and into For You when every lane was asleep (ADR 0347)`() {
        val owner = owner()
        owner.snooze(laneId("a"))
        assertEquals(setOf(dialKey("a")), owner.state.value.snoozed)
        owner.wake(dialKey("a"))
        assertEquals(emptySet<ForYouLaneDialKey>(), owner.state.value.snoozed)
        assertEquals(listOf("a", "b", "c"), owner.labels)
        owner.skip(8)
        assertTrue("a" in owner.posts.lanes().takeLast(4))

        listOf("a", "b", "c").forEach { owner.snooze(laneId(it)) }
        owner.startOver()
        assertEquals(ForYouMixState.NoLanes, owner.state.value.mix)
        owner.wake(dialKey("b"))
        assertEquals(listOf("b"), owner.labels)
        assertEquals(setOf(dialKey("a"), dialKey("c")), owner.state.value.snoozed)
    }

    @Test fun `More like this Codex shows which of its lanes are asleep (ADR 0347)`() {
        val owner = owner()
        owner.snooze(laneId("a"))
        engine.pendingSeed = CodexLaneSeed(DIAL_PROFILE, "codex-1", "Album", listOf(CodexLaneTag(DECK_SOURCE, "a")))
        assertEquals(listOf("b", "c"), owner.labels)
        assertEquals(setOf(dialKey("a")), owner.state.value.snoozed)
        owner.wake(dialKey("a"))
        assertTrue("Album" in owner.labels)
    }

    @Test fun `a Mix whose awake lanes have run out takes a fresh plan's lanes, and ends when it brings none (ADR 0347)`() {
        val engine = FakeForYouEngine(listOf("a", "b"), pages = 1)
        val owner = ForYouDeckViewModel(engine, deckWiring(writeScope, dials = dials, clock = { now })).also { it.synchronize(deckEnvironment()) }
        owner.snooze(laneId("b"))
        engine.tags = listOf("a", "b", "c")
        owner.skip(FakeForYouEngine.PAGE * 3)

        assertEquals(FakeForYouEngine.PAGE, owner.posts.lanes().count { it == "c" })
        assertTrue(owner.deck.finished)
        assertEquals(listOf("a", "c"), owner.labels)
    }

    @Test fun `the remembered deck waits for the dials and leaves out a snoozed lane's cards (ADR 0347)`() = runTest {
        val first = owner()
        first.skip(1)
        val remembered = first.posts.drop(1)
        assertTrue("a" in remembered.lanes())
        dials.update(DIAL_PROFILE) { it.copy(snoozed = mapOf(dialKey("a") to day.toEpochDay())) }
        engine.lastDeck = remembered
        engine.planGate = CompletableDeferred()
        val slow = object : ForYouLaneDialsRepository by dials {
            val gate = CompletableDeferred<Unit>()
            override fun observe(profileId: String) = flow {
                gate.await()
                emitAll(dials.observe(profileId))
            }
        }

        val next = ForYouDeckViewModel(engine, deckWiring(writeScope, trails = trails, verdicts = verdicts, dials = slow, clock = { now }))
        next.synchronize(deckEnvironment())
        slow.gate.complete(Unit)

        assertEquals(remembered.filterNot { it.lane() == "a" }.map(Post::id), next.posts.map(Post::id))
    }

    @Test fun `snoozes, hides, unhides, resets, skips, held writes and midnight in any order keep the deck whole and asleep lanes out (ADR 0347)`() {
        val seeds = 0 until 40
        for (seed in seeds) {
            val random = Random(seed)
            now = at(day, LocalTime.NOON)
            val dials = GatedDials()
            val engine = FakeForYouEngine(listOf("a", "b", "c")).apply { trending = listOf("t") }
            val owner = ForYouDeckViewModel(engine, deckWiring(writeScope, trails = trails, dials = dials, clock = { now }))
            owner.synchronize(deckEnvironment())
            val asleep = mutableSetOf<String>()
            var hiddenTag: String? = null
            val moves = mutableListOf<Int>()
            repeat(24) { step ->
                val case = "seed $seed step $step moves $moves"
                val before = owner.deck.posts.map(Post::id)
                val move = random.nextInt(8)
                moves += move
                when (move) {
                    0 -> owner.state.value.lanes.filter { it.label != "t" }.randomOrNull(random)?.let { lane ->
                        owner.snooze(lane.laneId)
                        asleep += lane.label
                    }
                    1 -> {
                        hiddenTag = listOf("a", "b", "c").random(random)
                        owner.synchronize(deckEnvironment(hiding(hiddenTag!!)))
                    }
                    2 -> {
                        hiddenTag = null
                        owner.synchronize(deckEnvironment())
                    }
                    3 -> owner.startOver()
                    4 -> if (dials.gate == null) {
                        now += DAY
                        asleep.clear()
                    }
                    5 -> dials.gate = dials.gate ?: CompletableDeferred()
                    6 -> dials.gate?.complete(Unit).also { dials.gate = null }
                    else -> owner.skip(random.nextInt(1, 6))
                }
                if (dials.gate == null) {
                    val live = owner.state.value.lanes.map(ForYouLaneChoice::label)
                    assertTrue(case, live.none { it in asleep || it == hiddenTag })
                }
                if (move == 0 || move == 4 || move == 6) assertEquals(case, before, owner.deck.posts.map(Post::id).take(before.size))
                assertNotEquals(case, ForYouMixState.NoLanes, owner.state.value.mix)
            }
            dials.gate?.complete(Unit)
            owner.skip(8)
            val dealtLate = owner.posts.lanes().takeLast(4)
            assertTrue("seed $seed moves $moves", dealtLate.none { it in asleep || it == hiddenTag })
            now += DAY
            owner.skip(8)
            assertTrue("seed $seed moves $moves", owner.labels.containsAll(listOf("a", "b", "c") - setOfNotNull(hiddenTag)))
        }
    }

    private companion object {
        const val DAY = 24 * 60 * 60 * 1000L
    }
}
