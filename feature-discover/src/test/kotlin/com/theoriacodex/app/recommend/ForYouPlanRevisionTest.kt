package com.theoriacodex.app.recommend

import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.ForYouVerdictRepository
import com.theoriacodex.data.repository.InMemoryForYouLaneDialsRepository
import com.theoriacodex.data.repository.InMemoryForYouVerdictRepository
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertTrue
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ForYouPlanRevisionTest {
    private companion object {
        const val SOON = 500L
    }

    private enum class Point { Dials, Plan, Skips, Deck }

    private enum class Change(val snoozedFirst: Boolean, val hiddenFirst: Boolean, val ends: Boolean) {
        Snooze(false, false, false),
        Hide(false, false, false),
        Reset(true, false, true),
        Expire(true, false, true),
        Unhide(false, true, true),
    }

    private class GatedVerdicts(private val inner: ForYouVerdictRepository) : ForYouVerdictRepository by inner {
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun skippedBetween(profileId: String, sinceEpochMs: Long, untilEpochMs: Long, limit: Int): Set<PostId> {
            gate?.await()
            return inner.skippedBetween(profileId, sinceEpochMs, untilEpochMs, limit)
        }
    }

    private class HookedEngine(val lanes: FakeForYouEngine) : ForYouRouteEngine by lanes {
        var deckGate: CompletableDeferred<Unit>? = null
        var onPlan: suspend (Int) -> Unit = {}
        private var plans = 0

        override suspend fun lanes(request: ForYouFeedRequest): List<ForYouLane> {
            onPlan(plans++)
            return lanes.lanes(request)
        }

        override suspend fun lastDeck(request: ForYouFeedRequest): List<Post> {
            deckGate?.await()
            return emptyList()
        }
    }

    private val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After fun tearDown() {
        writeScope.cancel()
        Dispatchers.resetMain()
    }

    private val ForYouDeckViewModel.labels get() = state.value.lanes.map(ForYouLaneChoice::label)

    private inner class Run(val tags: List<String>, val point: Point, val change: Change, val scope: TestScope) {
        var now = NOON
        val dials = FlakyDials(InMemoryForYouLaneDialsRepository { now })
        val verdicts = GatedVerdicts(InMemoryForYouVerdictRepository())
        val engine = HookedEngine(FakeForYouEngine(tags))
        val expiry = NOON + SOON
        lateinit var owner: ForYouDeckViewModel

        private suspend fun snoozeB(until: Long) = dials.update(DIAL_PROFILE) { it.copy(snoozedUntil = mapOf(dialKey("b") to until)) }

        suspend fun start(gated: Boolean = true) {
            if (change.snoozedFirst) snoozeB(if (change == Change.Expire) expiry else NEXT_MIDNIGHT)
            if (gated) when (point) {
                Point.Dials -> dials.gate = CompletableDeferred()
                Point.Plan -> engine.lanes.planGate = CompletableDeferred()
                Point.Skips -> verdicts.gate = CompletableDeferred()
                Point.Deck -> engine.deckGate = CompletableDeferred()
            }
            owner = ForYouDeckViewModel(engine, deckWiring(writeScope, verdicts = verdicts, clock = { now }, dials = dials))
            owner.synchronize(deckEnvironment(if (change.hiddenFirst) hiding("b") else AppSettings()))
        }

        suspend fun alter() {
            when (change) {
                Change.Snooze -> snoozeB(NEXT_MIDNIGHT)
                Change.Hide -> owner.synchronize(deckEnvironment(hiding("b")))
                Change.Reset -> owner.warmLanes()
                Change.Expire -> {
                    now = expiry
                    scope.testScheduler.advanceTimeBy(SOON)
                    scope.testScheduler.runCurrent()
                }
                Change.Unhide -> owner.synchronize(deckEnvironment())
            }
        }

        fun release() {
            dials.gate?.complete(Unit)
            engine.lanes.planGate?.complete(Unit)
            verdicts.gate?.complete(Unit)
            engine.deckGate?.complete(Unit)
        }

        fun expected(): List<String> = if (change.ends) tags else tags - "b"
    }

    @Test fun `a plan settles on the eligibility of the moment it is installed, however it changes at each suspension of the planning (ADR 0248)`() = runTest {
        for (tags in listOf(listOf("a", "b", "c"), listOf("b"))) {
            for (point in Point.entries) {
                for (change in Change.entries) {
                    val run = Run(tags, point, change, this)
                    run.start()
                    run.alter()
                    run.release()
                    testScheduler.runCurrent()
                    val case = "$tags: $change while $point is held"
                    assertEquals(case, run.expected(), run.owner.labels)
                    assertEquals(case, run.owner.eligibilityRevision, run.owner.plannedRevision)
                    if (run.expected().isEmpty()) assertEquals(case, ForYouMixState.NoLanes, run.owner.state.value.mix)
                    else assertTrue(case, run.owner.state.value.mix != ForYouMixState.NoLanes)
                }
            }
        }
    }

    @Test fun `a plan that keeps going stale is replanned three times, then a plan with lanes is installed and an empty one starts over (ADR 0248)`() = runTest {
        val busy = Run(listOf("a", "b", "c"), Point.Plan, Change.Snooze, this)
        busy.engine.onPlan = { n -> if (n < 3) busy.owner.synchronize(deckEnvironment(if (n % 2 == 0) hiding("z") else AppSettings())) }
        busy.start(gated = false)
        assertEquals(3, busy.engine.lanes.builds)
        assertEquals(listOf("a", "b", "c"), busy.owner.labels)

        val idle = Run(listOf("b"), Point.Plan, Change.Reset, this)
        idle.engine.onPlan = { n ->
            if (n < 3) idle.owner.synchronize(deckEnvironment(if (n % 2 == 0) hiding("z") else AppSettings()))
            if (n == 2) idle.dials.update(DIAL_PROFILE) { it.copy(snoozedUntil = emptyMap()) }
        }
        idle.start(gated = false)
        assertEquals(4, idle.engine.lanes.builds)
        assertEquals(listOf("b"), idle.owner.labels)
        assertEquals(idle.owner.eligibilityRevision, idle.owner.plannedRevision)
    }
}
