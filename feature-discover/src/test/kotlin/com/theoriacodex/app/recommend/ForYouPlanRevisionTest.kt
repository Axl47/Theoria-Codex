package com.theoriacodex.app.recommend

import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.ForYouVerdictRepository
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
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ForYouPlanRevisionTest {
    private enum class Point { Plan, Skips, Deck }

    private enum class Change(val hiddenFirst: Array<String>, val expected: List<String>) {
        Hide(emptyArray(), listOf("t")),
        Unhide(arrayOf("b", "t"), listOf("b")),
        Media(emptyArray(), listOf("b")),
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
            lanes.tags = listOf("b").filterNot { request.blocked().hidesSeed(DECK_SOURCE, listOf(it)) }.ifEmpty { listOf("t") }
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

    private class Run(val point: Point, val change: Change, writeScope: CoroutineScope) {
        val verdicts = GatedVerdicts(InMemoryForYouVerdictRepository())
        val engine = HookedEngine(FakeForYouEngine(emptyList()))
        val owner = ForYouDeckViewModel(engine, deckWiring(writeScope, verdicts = verdicts))

        fun start() {
            when (point) {
                Point.Plan -> engine.lanes.planGate = CompletableDeferred()
                Point.Skips -> verdicts.gate = CompletableDeferred()
                Point.Deck -> engine.deckGate = CompletableDeferred()
            }
            owner.synchronize(deckEnvironment(hiding(*change.hiddenFirst)))
        }

        fun alter() = when (change) {
            Change.Hide -> owner.synchronize(deckEnvironment(hiding("b")))
            Change.Unhide -> owner.synchronize(deckEnvironment())
            Change.Media -> owner.synchronize(deckEnvironment(media = ForYouMedia.Stills))
        }

        fun release() {
            engine.lanes.planGate?.complete(Unit)
            verdicts.gate?.complete(Unit)
            engine.deckGate?.complete(Unit)
        }
    }

    @Test fun `a plan is installed only for the inputs current when it lands, however they change at each suspension of the planning (ADR 0249)`() {
        for (point in Point.entries) {
            for (change in Change.entries) {
                val run = Run(point, change, writeScope)
                run.start()
                run.alter()
                run.release()
                val case = "$change while $point is held"
                assertEquals(case, change.expected, run.owner.labels)
                assertTrue(case, run.owner.state.value.mix != ForYouMixState.NoLanes)
                if (change == Change.Media) assertEquals(case, ForYouMedia.Stills, run.engine.lanes.planned.last().media)
            }
        }
    }

    @Test fun `a plan whose inputs keep changing is planned again each time, and the repeats end once they hold still (ADR 0249)`() {
        val run = Run(Point.Plan, Change.Hide, writeScope)
        run.engine.onPlan = { n -> if (n < 3) run.owner.synchronize(deckEnvironment(if (n % 2 == 0) hiding("z") else AppSettings())) }

        run.owner.synchronize(deckEnvironment())

        assertEquals(4, run.engine.lanes.builds)
        assertEquals(listOf("b"), run.owner.labels)
    }
}
