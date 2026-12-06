package com.theoriacodex.app.recommend

import com.theoriacodex.data.repository.ForYouLaneDialKey
import com.theoriacodex.data.repository.ForYouLaneDials
import com.theoriacodex.data.repository.ForYouLaneDialsRepository
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal class ForYouLaneControls(
    private val repository: ForYouLaneDialsRepository,
    private val scope: CoroutineScope,
    private val onWriteFailed: () -> Unit,
    private val onChanged: () -> Unit,
) {
    private var dials = ForYouLaneDials()
    private var loaded = CompletableDeferred<Unit>()
    private var observing: Job? = null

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
        mix.baseWeights = mix.every.associate { it.origin.laneId to baseWeight(it.lane) }.filterValues { it != 1.0 }
    }

    fun showLess(profileId: String, lane: ForYouLane) = write(profileId) { it.copy(showLess = it.showLess + lane.anchor()) }

    fun showMore(profileId: String, lane: ForYouLane) =
        write(profileId) { dials -> dials.copy(showLess = dials.showLess - lane.tags.mapTo(mutableSetOf()) { ForYouLaneDialKey.of(lane.source, it) }) }

    private fun write(profileId: String, transform: (ForYouLaneDials) -> ForYouLaneDials) {
        scope.launch {
            runCatchingPreservingCancellation { repository.update(profileId, transform) }.onFailure { onWriteFailed() }
        }
    }

    private fun baseWeight(lane: ForYouLane): Double =
        (if (lane.codexId != null) CODEX_LANE_WEIGHT else 1.0) *
            (if (lane.tags.matchesDial(lane.source, dials.showLess)) SHOW_LESS_WEIGHT else 1.0)

    private companion object {
        const val SHOW_LESS_WEIGHT = 0.25
        const val CODEX_LANE_WEIGHT = 3.0
    }
}

private fun ForYouLane.anchor() = ForYouLaneDialKey.of(source, tags.first())
