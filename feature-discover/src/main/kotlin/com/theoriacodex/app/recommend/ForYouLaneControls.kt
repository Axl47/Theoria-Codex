package com.theoriacodex.app.recommend

import com.theoriacodex.app.triage.TriageDeck
import com.theoriacodex.data.repository.ForYouBlacklistEntry
import com.theoriacodex.data.repository.ForYouLaneDialKey
import com.theoriacodex.data.repository.ForYouLaneDials
import com.theoriacodex.data.repository.ForYouLaneDialsRepository
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.Post
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal class ForYouLaneControls(
    private val repository: ForYouLaneDialsRepository,
    private val clock: () -> Long,
    private val hidden: () -> List<ForYouBlacklistEntry>,
    private val scope: CoroutineScope,
    private val onWriteFailed: () -> Unit,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    var dials: ForYouLaneDials? = null
    private var lastSnoozed = emptySet<ForYouLaneDialKey>()
    private val gone = MutableStateFlow(emptySet<String>())

    val snoozedLanes: StateFlow<Set<String>> = gone.asStateFlow()

    fun snoozed(): Set<ForYouLaneDialKey> = dials?.snoozedAt(clock()).orEmpty()

    fun suppresses(lane: ForYouLane, snoozed: Set<ForYouLaneDialKey> = snoozed()): Boolean =
        hidden().hidesSeed(lane.source, lane.tags) || lane.tags.matchesDial(lane.source, snoozed)

    suspend fun read(profileId: String): ForYouLaneDials = repository.observe(profileId).first().also { if (dials == null) dials = it }

    fun forget() {
        dials = null
        lastSnoozed = emptySet()
    }

    fun woke(): Set<ForYouLaneDialKey> {
        val snoozed = snoozed()
        return (lastSnoozed - snoozed).also { lastSnoozed = snoozed }
    }

    fun reconcile(mix: ForYouMix, deck: TriageDeck): Set<ForYouLaneDialKey> {
        val snoozed = snoozed()
        val softened = dials?.showLess.orEmpty()
        mix.baseWeights = mix.every.associate { it.origin.laneId to baseWeight(it.lane, softened) }.filterValues { it != 1.0 }
        mix.hideLanes { suppresses(it, snoozed) }
        gone.value = mix.every.filter { it.lane.tags.matchesDial(it.lane.source, snoozed) }.mapTo(mutableSetOf()) { it.origin.laneId }
        passOver(mix, deck)
        return woke()
    }

    fun passOver(mix: ForYouMix, deck: TriageDeck) {
        val ids = mix.released.filter { post -> mix.lanes.isEmpty() || laneOf(mix, post) in gone.value }.mapTo(mutableSetOf(), Post::id)
        val state = deck.state.value
        if (ids.any { it !in state.elsewhere || it == state.restored }) deck.passOver(ids, forgetUndo = false)
    }

    fun hides(mix: ForYouMix?, post: Post, snoozed: Set<String>): Boolean = mix != null && laneOf(mix, post) in snoozed

    fun showLess(profileId: String, lane: ForYouLane) = write(profileId) { it.copy(showLess = it.showLess + lane.anchor()) }

    fun showMore(profileId: String, lane: ForYouLane) =
        write(profileId) { dials -> dials.copy(showLess = dials.showLess - lane.tags.mapTo(mutableSetOf()) { ForYouLaneDialKey.of(lane.source, it) }) }

    fun snooze(profileId: String, lane: ForYouLane) {
        val today = LocalDate.ofInstant(Instant.ofEpochMilli(clock()), zone())
        val until = today.plusDays(1).atStartOfDay(zone()).toInstant().toEpochMilli()
        write(profileId) { it.copy(snoozedUntil = it.snoozedUntil + (lane.anchor() to until)) }
    }

    fun wake(profileId: String) = write(profileId) { it.copy(snoozedUntil = emptyMap()) }

    private fun write(profileId: String, transform: (ForYouLaneDials) -> ForYouLaneDials) {
        scope.launch {
            runCatchingPreservingCancellation { repository.update(profileId, transform) }.onFailure { onWriteFailed() }
        }
    }

    private fun laneOf(mix: ForYouMix, post: Post): String? = (mix.origins[post.id] as? DeckOrigin.Lane)?.laneId

    private fun baseWeight(lane: ForYouLane, softened: Set<ForYouLaneDialKey>): Double =
        (if (lane.codexId != null) CODEX_LANE_WEIGHT else 1.0) * (if (lane.tags.matchesDial(lane.source, softened)) SHOW_LESS_WEIGHT else 1.0)

    private companion object {
        const val SHOW_LESS_WEIGHT = 0.25
        const val CODEX_LANE_WEIGHT = 3.0
    }
}

private fun ForYouLane.anchor() = ForYouLaneDialKey.of(source, tags.first())
