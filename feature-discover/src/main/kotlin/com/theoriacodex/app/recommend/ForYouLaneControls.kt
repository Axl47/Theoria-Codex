package com.theoriacodex.app.recommend

import com.theoriacodex.app.triage.TriageDeck
import com.theoriacodex.data.repository.ForYouBlacklistEntry
import com.theoriacodex.data.repository.ForYouLaneDialKey
import com.theoriacodex.data.repository.ForYouLaneDials
import com.theoriacodex.data.repository.ForYouLaneDialsRepository
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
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
    private var passedOver = emptySet<PostId>()
    private val gone = MutableStateFlow(emptySet<PostId>())

    val withdrawn: StateFlow<Set<PostId>> = gone.asStateFlow()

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
                loaded.complete(Unit)
                arm()
                onChanged()
            }
        }
    }

    suspend fun ready() = loaded.await()

    fun reset() {
        tracked = emptySet()
        passedOver = emptySet()
        gone.value = emptySet()
    }

    fun planned(snoozed: Set<ForYouLaneDialKey>) {
        tracked = snoozed
    }

    fun woke(): Set<ForYouLaneDialKey> = tracked - snoozed()

    fun restored(woke: Set<ForYouLaneDialKey>) {
        tracked -= woke
    }

    fun reconcile(mix: ForYouMix, deck: TriageDeck): Set<ForYouLaneDialKey> {
        val snoozed = snoozed()
        val softened = dials?.showLess.orEmpty()
        mix.baseWeights = mix.every.associate { it.origin.laneId to baseWeight(it.lane, softened) }.filterValues { it != 1.0 }
        mix.hideLanes { suppresses(it, snoozed) }
        gone.value = withdrawnFrom(mix, snoozed)
        passOver(deck)
        return woke().also { tracked += snoozed }
    }

    fun passOver(deck: TriageDeck) {
        val state = deck.state.value
        val woken = passedOver - gone.value
        if (woken.isNotEmpty()) deck.reinstate(woken)
        val ahead = state.posts.drop(state.index).mapTo(mutableSetOf(), Post::id)
        val fresh = gone.value.filterTo(mutableSetOf()) { it in ahead && (it !in state.elsewhere || it == state.restored) }
        if (fresh.isNotEmpty()) deck.passOver(fresh, forgetUndo = false)
        passedOver = passedOver - woken + fresh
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
                delay((until - clock()).coerceAtLeast(1))
                expiry = null
                arm(after = until)
                onChanged()
            }
        }
    }

    private fun withdrawnFrom(mix: ForYouMix, snoozed: Set<ForYouLaneDialKey>): Set<PostId> {
        if (snoozed.isEmpty()) return emptySet()
        val lanes = mix.every.filter { it.lane.tags.matchesDial(it.lane.source, snoozed) }.mapTo(mutableSetOf()) { it.origin.laneId }
        return mix.released.filter { post ->
            when (val origin = mix.origins[post.id]) {
                null -> true
                is DeckOrigin.Lane -> mix.lanes.isEmpty() || origin.laneId in lanes
                else -> mix.lanes.isEmpty()
            }
        }.mapTo(mutableSetOf(), Post::id)
    }

    private fun baseWeight(lane: ForYouLane, softened: Set<ForYouLaneDialKey>): Double =
        (if (lane.codexId != null) CODEX_LANE_WEIGHT else 1.0) * (if (lane.tags.matchesDial(lane.source, softened)) SHOW_LESS_WEIGHT else 1.0)

    private companion object {
        const val SHOW_LESS_WEIGHT = 0.25
        const val CODEX_LANE_WEIGHT = 3.0
    }
}

private fun ForYouLane.anchor() = ForYouLaneDialKey.of(source, tags.first())
