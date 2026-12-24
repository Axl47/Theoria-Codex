package com.theoriacodex.app.recommend

import com.theoriacodex.data.repository.ForYouLaneDialKey
import com.theoriacodex.data.repository.ForYouLaneDials
import com.theoriacodex.data.repository.ForYouLaneDialsRepository
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal class ForYouLaneControls(
    private val repository: ForYouLaneDialsRepository,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val onWriteFailed: () -> Unit,
    private val onChanged: () -> Unit,
) {
    private var dials = ForYouLaneDials()
    private var loaded = CompletableDeferred<Unit>()
    private var observing: Job? = null
    private var lessMood = false

    fun watch(profileId: String) {
        observing?.cancel()
        dials = ForYouLaneDials()
        loaded = CompletableDeferred()
        observing = scope.launch {
            repository.observe(profileId).collect { next ->
                dials = next
                onChanged()
                loaded.complete(Unit)
            }
        }
    }

    suspend fun ready() = loaded.await()

    fun weigh(mix: ForYouMix) {
        val moodLanes = mix.every.count { it.lane.mood }
        mix.baseWeights = mix.every.associate { it.origin.laneId to if (it.lane.mood) moodWeight(moodLanes) else baseWeight(it.lane) }.filterValues { it != 1.0 }
    }

    fun snoozed(): Set<ForYouLaneDialKey> = dials.snoozedOn(today())

    fun snooze(profileId: String, lane: ForYouLane) = write(profileId) { dials, today -> dials.copy(snoozed = dials.snoozed + (lane.anchor() to today)) }

    fun wake(profileId: String, lane: ForYouLaneDialKey) = write(profileId) { dials, _ -> dials.copy(snoozed = dials.snoozed - lane) }

    fun softenMood(less: Boolean) {
        lessMood = less
        onChanged()
    }

    fun showLess(profileId: String, lane: ForYouLane) = if (lane.mood) softenMood(true) else write(profileId) { dials, _ -> dials.copy(showLess = dials.showLess + lane.anchor()) }

    fun showMore(profileId: String, lane: ForYouLane) = if (lane.mood) softenMood(false) else write(profileId) { dials, _ ->
        dials.copy(showLess = dials.showLess - lane.tags.mapTo(mutableSetOf()) { ForYouLaneDialKey.of(lane.source, it) })
    }

    private fun write(profileId: String, transform: (ForYouLaneDials, today: Long) -> ForYouLaneDials) {
        val today = today()
        scope.launch {
            runCatchingPreservingCancellation {
                repository.update(profileId) { dials -> transform(dials, today).let { it.copy(snoozed = it.snoozed.filterValues { day -> day >= today }) } }
            }.onFailure { onWriteFailed() }
        }
    }

    private fun today(): Long = Instant.ofEpochMilli(clock()).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()

    private fun moodWeight(lanes: Int): Double =
        CODEX_LANE_WEIGHT * (CODEX_LANES.toDouble() / lanes).coerceAtMost(1.0) * (if (lessMood) SHOW_LESS_WEIGHT else 1.0)

    private fun baseWeight(lane: ForYouLane): Double =
        (if (lane.codexId != null) CODEX_LANE_WEIGHT else 1.0) *
            (if (lane.tags.matchesDial(lane.source, dials.showLess)) SHOW_LESS_WEIGHT else 1.0)

    private companion object {
        const val SHOW_LESS_WEIGHT = 0.25
        const val CODEX_LANE_WEIGHT = 3.0
        const val CODEX_LANES = 4
    }
}

private fun ForYouLane.anchor() = ForYouLaneDialKey.of(source, tags.first())
