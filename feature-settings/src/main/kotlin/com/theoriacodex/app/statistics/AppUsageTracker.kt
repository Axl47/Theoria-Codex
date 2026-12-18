package com.theoriacodex.app.statistics

import android.os.SystemClock
import java.time.Clock
import java.time.Instant
import com.theoriacodex.data.repository.splitDailyUsage
import com.theoriacodex.data.repository.CodexUsageTarget
import com.theoriacodex.data.repository.DEFAULT_MAIN_PROFILE_ID
import com.theoriacodex.data.repository.ScopedUsageDurationDelta
import com.theoriacodex.data.repository.StatisticsRepository
import com.theoriacodex.data.repository.UsageDurationDelta
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class StatisticsUsageCategory {
    BROWSING,
    WATCHING,
    CODEX,
    READING,
    ANIME,
}

class AppUsageTracker constructor(
    private val repository: StatisticsRepository,
    private val scope: CoroutineScope,
    private val elapsedRealtime: () -> Long = SystemClock::elapsedRealtime,
    tickIntervalMs: Long = LIVE_USAGE_TICK_MS,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val initialProfileId: String = DEFAULT_MAIN_PROFILE_ID,
    private val checkpointIntervalMs: Long = USAGE_CHECKPOINT_INTERVAL_MS,
    private val flushPendingWrites: suspend () -> Unit = {},
) {
    private var intervalWallStart = clock.instant()
    private val events = Channel<Pair<UsageEvent, UsageMoment>>(capacity = Channel.UNLIMITED)
    private val mutableLiveUsage = MutableStateFlow(ScopedUsageDurationDelta(initialProfileId, UsageDurationDelta()))
    val liveUsage: StateFlow<ScopedUsageDurationDelta> = mutableLiveUsage.asStateFlow()
    private val ownerJob: Job = scope.launch { consumeEvents() }
    private val tickerJob: Job? = tickIntervalMs.takeIf { it > 0L }?.let { interval ->
        scope.launch {
            while (isActive) {
                delay(interval)
                post(UsageEvent.Refresh)
            }
        }
    }

    fun onForeground() {
        post(UsageEvent.Foreground)
    }

    fun onBackground() {
        post(UsageEvent.Background)
    }

    fun onCategoryChanged(category: StatisticsUsageCategory?) {
        post(UsageEvent.CategoryChanged(category))
    }

    fun onCodexTargetChanged(target: CodexUsageTarget?) {
        post(UsageEvent.TargetChanged(target))
    }

    fun onProfileChanged(profileId: String) {
        post(UsageEvent.ProfileChanged(profileId))
    }

    suspend fun followActiveProfile(activeProfileIds: Flow<String>, scope: CoroutineScope): Job {
        onProfileChanged(activeProfileIds.first())
        return scope.launch { activeProfileIds.distinctUntilChanged().collect(::onProfileChanged) }
    }

    fun refreshLiveUsage() {
        post(UsageEvent.Refresh)
    }

    suspend fun awaitIdle() {
        val completion = CompletableDeferred<Unit>()
        post(UsageEvent.Barrier(completion))
        completion.await()
    }

    suspend fun checkpoint() {
        val completion = CompletableDeferred<Unit>()
        post(UsageEvent.Checkpoint(completion))
        completion.await()
    }

    fun close() {
        tickerJob?.cancel()
        ownerJob.cancel()
        events.close()
    }

    private fun post(event: UsageEvent) {
        events.trySend(event to UsageMoment(elapsedRealtime(), clock.instant()))
    }

    private suspend fun consumeEvents() {
        var state = UsageTrackingState(profileId = initialProfileId, intervalStartedAtMs = elapsedRealtime())
        for ((event, at) in events) {
            state = handleEvent(state, event, at)
        }
    }

    private suspend fun handleEvent(
        state: UsageTrackingState,
        event: UsageEvent,
        at: UsageMoment,
    ): UsageTrackingState = when (event) {
        UsageEvent.Foreground -> handleForeground(state, at)
        UsageEvent.Background -> handleBackground(state, at)
        is UsageEvent.CategoryChanged -> handleCategoryChanged(state, event.category, at)
        is UsageEvent.TargetChanged -> {
            if (state.target == event.target) state else {
                val nextStart = if (state.foreground) flushState(state, at) else state.intervalStartedAtMs
                clearLiveUsage(state.profileId)
                state.copy(target = event.target, intervalStartedAtMs = nextStart)
            }
        }
        is UsageEvent.ProfileChanged -> handleProfileChanged(state, event.profileId, at)
        UsageEvent.Refresh -> refreshLiveUsage(state, at)
        is UsageEvent.Checkpoint -> handleCheckpoint(state, event.completion, at)
        is UsageEvent.Barrier -> state.also { event.completion.complete(Unit) }
    }

    private suspend fun handleForeground(state: UsageTrackingState, at: UsageMoment): UsageTrackingState {
        if (state.foreground) return state
        clearLiveUsage(state.profileId)
        runCatchingPreservingCancellation { repository.recordAppOpen(state.profileId) }
        intervalWallStart = at.wall
        return state.copy(foreground = true, intervalStartedAtMs = at.elapsedMs)
    }

    private suspend fun handleBackground(state: UsageTrackingState, at: UsageMoment): UsageTrackingState {
        if (!state.foreground) return state
        val nextStart = flushState(state, at)
        clearLiveUsage(state.profileId)
        runCatchingPreservingCancellation { flushPendingWrites() }
        return state.copy(foreground = false, intervalStartedAtMs = nextStart)
    }

    private suspend fun handleCategoryChanged(
        state: UsageTrackingState,
        category: StatisticsUsageCategory?,
        at: UsageMoment,
    ): UsageTrackingState {
        if (state.category == category) return state
        val nextStart = if (state.foreground) flushState(state, at) else state.intervalStartedAtMs
        clearLiveUsage(state.profileId)
        return state.copy(category = category, intervalStartedAtMs = nextStart)
    }

    private suspend fun handleProfileChanged(
        state: UsageTrackingState,
        rawProfileId: String,
        at: UsageMoment,
    ): UsageTrackingState {
        val normalized = rawProfileId.trim()
        if (normalized.isBlank() || normalized == state.profileId) return state
        val nextStart = if (state.foreground) flushState(state, at) else state.intervalStartedAtMs
        clearLiveUsage(normalized)
        return state.copy(profileId = normalized, intervalStartedAtMs = nextStart)
    }

    private suspend fun handleCheckpoint(
        state: UsageTrackingState,
        completion: CompletableDeferred<Unit>,
        at: UsageMoment,
    ): UsageTrackingState {
        return try {
            if (!state.foreground) state else {
                val nextStart = flushState(state, at)
                clearLiveUsage(state.profileId)
                state.copy(intervalStartedAtMs = nextStart)
            }
        } finally {
            completion.complete(Unit)
        }
    }

    private suspend fun refreshLiveUsage(state: UsageTrackingState, at: UsageMoment): UsageTrackingState {
        if (!state.foreground) {
            clearLiveUsage(state.profileId)
            return state
        }
        val elapsed = (at.elapsedMs - state.intervalStartedAtMs).coerceAtLeast(0L)
        if (checkpointIntervalMs > 0L && elapsed >= checkpointIntervalMs) {
            val nextStart = flushState(state, at)
            clearLiveUsage(state.profileId)
            return state.copy(intervalStartedAtMs = nextStart)
        }
        mutableLiveUsage.value = ScopedUsageDurationDelta(state.profileId, datedUsage(elapsed, state.category))
        return state
    }

    private fun clearLiveUsage(profileId: String) {
        mutableLiveUsage.value = ScopedUsageDurationDelta(profileId, UsageDurationDelta())
    }

    private suspend fun flushState(state: UsageTrackingState, at: UsageMoment): Long =
        flushInterval(state.profileId, state.intervalStartedAtMs, state.category, state.target, at)

    private fun datedUsage(elapsedMs: Long, category: StatisticsUsageCategory?): UsageDurationDelta {
        val usage = usageDelta(elapsedMs, category)
        return usage.copy(dailyUsage = splitDailyUsage(intervalWallStart, clock.zone, usage))
    }

    private suspend fun flushInterval(
        profileId: String,
        startedAtMs: Long,
        category: StatisticsUsageCategory?,
        target: CodexUsageTarget?,
        at: UsageMoment,
    ): Long {
        val delta = datedUsage(at.elapsedMs - startedAtMs, category)
        intervalWallStart = at.wall
        if (delta.dailyUsage.isNotEmpty()) {
            runCatchingPreservingCancellation { repository.addUsage(profileId, delta.dailyUsage, target) }
        }
        return at.elapsedMs
    }
}

internal fun usageDelta(
    elapsedMs: Long,
    category: StatisticsUsageCategory?,
): UsageDurationDelta {
    val normalized = elapsedMs.coerceAtLeast(0L)
    return UsageDurationDelta(
        totalMs = normalized,
        browsingMs = normalized.takeIf { category == StatisticsUsageCategory.BROWSING } ?: 0L,
        watchingMs = normalized.takeIf { category == StatisticsUsageCategory.WATCHING } ?: 0L,
        codexMs = normalized.takeIf { category == StatisticsUsageCategory.CODEX } ?: 0L,
        readingMs = normalized.takeIf { category == StatisticsUsageCategory.READING } ?: 0L,
        animeMs = normalized.takeIf { category == StatisticsUsageCategory.ANIME } ?: 0L,
    )
}

private data class UsageMoment(val elapsedMs: Long, val wall: Instant)

private sealed interface UsageEvent {
    data class TargetChanged(val target: CodexUsageTarget?) : UsageEvent
    data class ProfileChanged(val profileId: String) : UsageEvent
    data object Foreground : UsageEvent
    data object Background : UsageEvent
    data class CategoryChanged(val category: StatisticsUsageCategory?) : UsageEvent
    data object Refresh : UsageEvent
    data class Checkpoint(val completion: CompletableDeferred<Unit>) : UsageEvent
    data class Barrier(val completion: CompletableDeferred<Unit>) : UsageEvent
}

private data class UsageTrackingState(
    val profileId: String,
    val target: CodexUsageTarget? = null,
    val foreground: Boolean = false,
    val category: StatisticsUsageCategory? = null,
    val intervalStartedAtMs: Long,
)

private const val LIVE_USAGE_TICK_MS = 1_000L
private const val USAGE_CHECKPOINT_INTERVAL_MS = 60_000L
