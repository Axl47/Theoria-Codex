package com.theoriacodex.app.recommend

import com.theoriacodex.app.triage.TriageChoice
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.ForYouBlacklistEntry
import com.theoriacodex.data.repository.InMemoryForYouLaneDialsRepository
import kotlin.random.Random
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
class ForYouLaneInterleavingTest {
    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun `random interleavings of Show less with every other Mix event keep the dial invariants (ADR 0249)`() {
        repeat(SEQUENCES) { sequence -> Run(Random(sequence)).play(sequence) }
    }

    private class Model {
        val showLess = mutableMapOf<String, Set<String>>()

        fun softened(profile: String) = showLess[profile].orEmpty()
    }

    private class Run(private val random: Random) {
        private val engine = FakeForYouEngine(TAGS)
        private val actions = FakeDeckActions()
        private val dials = FlakyDials(InMemoryForYouLaneDialsRepository())
        private val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        private val model = Model()
        private var profile = PROFILES.first()
        private var hidden = emptySet<String>()
        private var media = ForYouMedia.Any
        private val held = mutableSetOf<String>()
        private val owner = ForYouDeckViewModel(engine, deckWiring(writeScope, actions = actions, dials = dials))
        private val log = mutableListOf<String>()
        private var active: String? = null
        private var synced: String? = null

        init {
            synchronize()
        }

        private fun synchronize() {
            if (synced != profile) active = null
            synced = profile
            val settings = AppSettings().copy(
                activeProfileId = profile,
                forYouBlacklistByProfile = mapOf(profile to hidden.map { ForYouBlacklistEntry(DECK_SOURCE, listOf(it)) }),
            )
            owner.synchronize(deckEnvironment(settings).copy(media = media))
        }

        fun play(sequence: Int) {
            try {
                repeat(STEPS) {
                    step()
                    check()
                }
            } catch (failure: AssertionError) {
                throw AssertionError("sequence $sequence after ${log.joinToString()}: ${failure.message}", failure)
            } finally {
                held.toList().forEach(engine::release)
                writeScope.cancel()
            }
        }

        private fun step() {
            val visible = owner.state.value.lanes
            val deck = owner.levels.value.first().deck
            when (random.nextInt(13)) {
                0 -> visible.randomOrNull(random)?.let { lane -> dial("less ${lane.label}", lane) { owner.showLess(it.laneId) } }
                1 -> visible.randomOrNull(random)?.let { lane -> dial("more ${lane.label}", lane) { owner.showMore(it.laneId) } }
                2 -> act("rebuild") {
                    active = null
                    owner.rebuild()
                }
                3 -> act("profile") {
                    profile = PROFILES.first { it != profile }
                    synchronize()
                }
                4 -> act("media") {
                    media = ForYouMedia.entries.random(random)
                    synchronize()
                }
                5 -> TAGS.random(random).let { tag ->
                    if (tag in held) act("release $tag") { held -= tag; engine.release(tag) }
                    else act("hold $tag") { held += tag; engine.hold(tag) }
                }
                6 -> TAGS.random(random).let { tag ->
                    act("toggle hide $tag") {
                        hidden = if (tag in hidden) hidden - tag else hidden + tag
                        synchronize()
                    }
                }
                7 -> act("reset") { owner.warmLanes() }
                8 -> act("undo") { deck.undo() }
                9, 10 -> deck.state.value.current?.let { card ->
                    val choice = if (random.nextBoolean()) TriageChoice.Like else TriageChoice.Skip
                    act("$choice ${card.id.sourcePostId}") { deck.decide(choice, card.id) }
                }
                11 -> act("fail next dial") { dials.failing = true }
                12 -> act("launch codex lane") {
                    engine.pendingSeed = CodexLaneSeed(profile, "fox", CODEX_NAME, listOf(CodexLaneTag(DECK_SOURCE, CODEX_TAG)))
                    active = profile
                }
            }
        }

        private fun dial(name: String, lane: ForYouLaneChoice, run: (ForYouLaneChoice) -> Unit) {
            act(name) {
                val tag = tagOf(lane.label)
                if (!dials.failing) {
                    model.showLess[profile] = if (name.startsWith("less")) model.softened(profile) + tag else model.softened(profile) - tag
                }
                run(lane)
            }
        }

        private fun act(name: String, run: () -> Unit) {
            log += name
            run()
        }

        private fun check() {
            val lanes = owner.state.value.lanes
            assertEquals("no lane twice", lanes.size, lanes.map { it.laneId }.toSet().size)
            lanes.forEach { lane -> assertEquals("softened ${lane.label}", tagOf(lane.label) in model.softened(profile), lane.softened) }
            if (lanes.isNotEmpty()) {
                val eligible = active == profile && CODEX_TAG !in hidden
                val shown = lanes.any { it.label == CODEX_NAME }
                assertTrue("Codex lane without an active seed for $profile", eligible || !shown)
                assertTrue("seed for $profile has no Codex lane", shown || !eligible)
            }
            assertTrue("a dial hid a tag", actions.hidden.isEmpty())
        }

        private fun tagOf(label: String) = if (label == CODEX_NAME) CODEX_TAG else label
    }

    private companion object {
        const val SEQUENCES = 200
        const val STEPS = 40
        val TAGS = listOf("a", "b", "c", "d")
        const val CODEX_NAME = "Foxes"
        const val CODEX_TAG = "a"
        val PROFILES = listOf(DIAL_PROFILE, "second")
    }
}
