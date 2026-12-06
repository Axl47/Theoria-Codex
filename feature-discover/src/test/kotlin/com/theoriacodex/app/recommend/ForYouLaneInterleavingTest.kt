package com.theoriacodex.app.recommend

import com.theoriacodex.app.triage.TriageChoice
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.ForYouBlacklistEntry
import com.theoriacodex.data.repository.InMemoryForYouLaneDialsRepository
import com.theoriacodex.domain.model.Post
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ForYouLaneInterleavingTest {
    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun `random interleavings of lane dials with every other Mix event keep the dial invariants (ADR 0248)`() {
        repeat(SEQUENCES) { sequence -> Run(Random(sequence)).play(sequence) }
    }

    private class Model {
        val showLess = mutableMapOf<String, Set<String>>()
        val snoozed = mutableMapOf<String, Map<String, Long>>()

        fun softened(profile: String) = showLess[profile].orEmpty()
        fun snoozedAt(profile: String, now: Long) = snoozed[profile].orEmpty().filterValues { it > now }.keys
    }

    private class Run(private val random: Random) {
        private val engine = FakeForYouEngine(TAGS)
        private val actions = FakeDeckActions()
        private var now = NOON
        private val dials = FlakyDials(InMemoryForYouLaneDialsRepository { now })
        private val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        private val model = Model()
        private var profile = PROFILES.first()
        private var hidden = emptySet<String>()
        private var media = ForYouMedia.Any
        private val held = mutableSetOf<String>()
        private val owner = ForYouDeckViewModel(engine, deckWiring(writeScope, actions = actions, clock = { now }, dials = dials))
        private val log = mutableListOf<String>()
        private var pending: String? = null
        private var active: String? = null
        private var synced: String? = null
        private var snoozedCodexTag = false

        init {
            synchronize()
        }

        private fun synchronize() {
            val taken = pending?.takeIf { it == profile }
            pending = null
            active = when {
                taken != null -> taken
                synced != profile -> null
                else -> active
            }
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
            when (random.nextInt(15)) {
                0 -> visible.randomOrNull(random)?.let { lane -> dial("snooze ${lane.label}", lane) { owner.snooze(it.laneId) } }
                1 -> visible.randomOrNull(random)?.let { lane -> dial("less ${lane.label}", lane) { owner.showLess(it.laneId) } }
                2 -> visible.randomOrNull(random)?.let { lane -> dial("more ${lane.label}", lane) { owner.showMore(it.laneId) } }
                3 -> act("rebuild") {
                    active = null
                    owner.rebuild()
                }
                4 -> act("profile") {
                    profile = PROFILES.first { it != profile }
                    synchronize()
                }
                5 -> act("media") {
                    media = ForYouMedia.entries.random(random)
                    synchronize()
                }
                6 -> act("clock") { now += random.nextLong(1, 20) * HOUR }
                7 -> TAGS.random(random).let { tag ->
                    if (tag in held) act("release $tag") { held -= tag; engine.release(tag) }
                    else act("hold $tag") { held += tag; engine.hold(tag) }
                }
                8 -> TAGS.random(random).let { tag ->
                    act("toggle hide $tag") {
                        hidden = if (tag in hidden) hidden - tag else hidden + tag
                        synchronize()
                    }
                }
                9 -> act("reset") {
                    if (!dials.failing) model.snoozed.remove(profile)
                    owner.warmLanes()
                }
                10 -> act("undo") { deck.undo() }
                11, 12 -> deck.state.value.current?.let { card ->
                    val choice = if (random.nextBoolean()) TriageChoice.Like else TriageChoice.Skip
                    act("$choice ${card.id.sourcePostId}") { deck.decide(choice, card.id) }
                }
                13 -> act("fail next dial") { dials.failing = true }
                14 -> act("launch codex lane") {
                    pending = profile
                    engine.pendingSeed = CodexLaneSeed(profile, "fox", CODEX_NAME, listOf(CodexLaneTag(DECK_SOURCE, CODEX_TAG)))
                }
            }
        }

        private fun dial(name: String, lane: ForYouLaneChoice, run: (ForYouLaneChoice) -> Unit) {
            act(name) {
                val tag = tagOf(lane.label)
                if (name.startsWith("snooze") && tag == CODEX_TAG) snoozedCodexTag = true
                if (dials.failing) return@act run(lane)
                when {
                    name.startsWith("snooze") -> model.snoozed[profile] = model.snoozed[profile].orEmpty() + (tag to nextMidnight())
                    name.startsWith("less") -> model.showLess[profile] = model.softened(profile) + tag
                    else -> model.showLess[profile] = model.softened(profile) - tag
                }
                run(lane)
            }
        }

        private fun act(name: String, run: () -> Unit) {
            log += name
            run()
        }

        private fun nextMidnight(): Long {
            val zone = ZoneId.systemDefault()
            return LocalDate.ofInstant(Instant.ofEpochMilli(now), zone).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        }

        private fun check() {
            val snoozed = model.snoozedAt(profile, now)
            val lanes = owner.state.value.lanes
            assertEquals("no lane twice", lanes.size, lanes.map { it.laneId }.toSet().size)
            assertTrue("snoozed lane in the Mix: $lanes vs $snoozed", lanes.none { tagOf(it.label) in snoozed })
            lanes.forEach { lane -> assertEquals("softened ${lane.label}", tagOf(lane.label) in model.softened(profile), lane.softened) }
            if (lanes.isNotEmpty()) {
                val eligible = active == profile && CODEX_TAG !in snoozed && CODEX_TAG !in hidden
                val shown = lanes.any { it.label == CODEX_NAME }
                assertTrue("Codex lane without an active seed for $profile", eligible || !shown)
                assertTrue("seed for $profile has no Codex lane", shown || !eligible || snoozedCodexTag)
            }
            val mixLevel = owner.levels.value.first()
            val deck = mixLevel.deck.state.value
            listOfNotNull(deck.current, deck.next).forEach { card ->
                assertFalse("snoozed card ${card.id.sourcePostId} is up", originTag(card) in snoozed)
            }
            assertTrue("snoozed card in the feed", mixLevel.feed.value.posts.none { originTag(it) in snoozed })
            assertTrue("a dial hid a tag", actions.hidden.isEmpty())
        }

        private fun originTag(post: Post): String? =
            (owner.originOf(post.id) as? DeckOrigin.Lane)?.label?.let(::tagOf)

        private fun tagOf(label: String) = if (label == CODEX_NAME) CODEX_TAG else label
    }

    private companion object {
        const val SEQUENCES = 200
        const val STEPS = 40
        const val HOUR = 3_600_000L
        val TAGS = listOf("a", "b", "c", "d")
        const val CODEX_NAME = "Foxes"
        const val CODEX_TAG = "a"
        val PROFILES = listOf(DIAL_PROFILE, "second")
    }
}
