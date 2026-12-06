package com.theoriacodex.app.recommend

import com.theoriacodex.data.repository.ForYouBlacklistEntry
import com.theoriacodex.data.repository.ForYouLaneDialKey
import com.theoriacodex.data.repository.ForYouLaneDials
import com.theoriacodex.data.repository.ForYouLaneDialsRepository
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.Post
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal class ForYouLaneControls(
    private val repository: ForYouLaneDialsRepository,
    private val clock: () -> Long,
    private val hidden: () -> List<ForYouBlacklistEntry>,
    private val scope: CoroutineScope,
    private val onWriteFailed: () -> Unit,
    private val onChanged: () -> Unit,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    private var dials: ForYouLaneDials? = null
    private var loaded = CompletableDeferred<Unit>()
    private var observing: Job? = null
    private var expiry: Job? = null
    private var armedFor: Long? = null
    private var tracked = emptySet<ForYouLaneDialKey>()
    private val gone = MutableStateFlow(NOTHING_WITHDRAWN)

    val withdrawn: StateFlow<(Post) -> Boolean> = gone.asStateFlow()

    fun snoozed(): Set<ForYouLaneDialKey> = dials?.snoozedAt(clock()).orEmpty()

    fun suppresses(lane: ForYouLane, snoozed: Set<ForYouLaneDialKey> = snoozed()): Boolean =
        hidden().hidesSeed(lane.source, lane.tags) || lane.tags.matchesDial(lane.source, snoozed)

    fun watch(profileId: String) {
        observing?.cancel()
        dials = null
        loaded = CompletableDeferred()
        reset()
        observing = scope.launch {
            repository.observe(profileId).collect { next ->
                dials = next
                arm()
                onChanged()
                loaded.complete(Unit)
            }
        }
    }

    suspend fun ready() = loaded.await()

    fun reset() {
        tracked = emptySet()
        gone.value = NOTHING_WITHDRAWN
    }

    fun planned(snoozed: Set<ForYouLaneDialKey>) {
        tracked = snoozed
    }

    fun woke(): Set<ForYouLaneDialKey> = tracked - snoozed()

    fun restored(woke: Set<ForYouLaneDialKey>) {
        tracked -= woke
    }

    fun reconcile(mix: ForYouMix): Set<ForYouLaneDialKey> {
        val snoozed = snoozed()
        val softened = dials?.showLess.orEmpty()
        mix.baseWeights = mix.every.associate { it.origin.laneId to baseWeight(it.lane, softened) }.filterValues { it != 1.0 }
        mix.hideLanes { suppresses(it, snoozed) }
        gone.value = withdrawnFrom(mix, snoozed)
        return woke().also { tracked += snoozed }
    }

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

    private fun arm(after: Long = Long.MIN_VALUE) {
        val next = dials?.snoozedUntil?.values?.filter { it > maxOf(clock(), after) }?.minOrNull()
        if (next == armedFor && expiry?.isActive == true) return
        expiry?.cancel()
        armedFor = next
        expiry = next?.let { until ->
            scope.launch {
                var waits = 0
                do delay((until - clock()).coerceAtLeast(1)) while (clock() < until && ++waits < MAX_CLOCK_WAITS)
                expiry = null
                arm(after = until)
                onChanged()
            }
        }
    }

    private fun withdrawnFrom(mix: ForYouMix, snoozed: Set<ForYouLaneDialKey>): (Post) -> Boolean {
        if (snoozed.isEmpty()) return NOTHING_WITHDRAWN
        val lanes = mix.every.filter { it.lane.tags.matchesDial(it.lane.source, snoozed) }.mapTo(mutableSetOf()) { it.origin.laneId }
        val noLanes = mix.lanes.isEmpty()
        return { post ->
            when (val origin = mix.origins[post.id]) {
                null -> true
                is DeckOrigin.Lane -> noLanes || origin.laneId in lanes
                else -> noLanes
            }
        }
    }

    private fun baseWeight(lane: ForYouLane, softened: Set<ForYouLaneDialKey>): Double =
        (if (lane.codexId != null) CODEX_LANE_WEIGHT else 1.0) * (if (lane.tags.matchesDial(lane.source, softened)) SHOW_LESS_WEIGHT else 1.0)

    private companion object {
        const val MAX_CLOCK_WAITS = 4
        const val SHOW_LESS_WEIGHT = 0.25
        const val CODEX_LANE_WEIGHT = 3.0
    }
}

internal val NOTHING_WITHDRAWN: (Post) -> Boolean = { false }

private fun ForYouLane.anchor() = ForYouLaneDialKey.of(source, tags.first())
