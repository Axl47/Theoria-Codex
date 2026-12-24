package com.theoriacodex.app.di

import com.theoriacodex.data.storage.AtomicJsonFileStore
import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.sources.http.HostOutageTracker
import com.theoriacodex.sources.http.RateLimit
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.serializer

internal fun persistRateLimits(
    file: File,
    tracker: HostOutageTracker,
    scope: CoroutineScope,
    store: AtomicJsonFileStore = AtomicJsonFileStore(),
): Job = scope.launch {
    val stored = runCatchingExceptionsPreservingCancellation {
        store.read(file, emptyMap(), HOLDS, LOG_AREA) { Diagnostics.report(LOG_AREA, "set aside unreadable rate limits") }
    }.onFailure { Diagnostics.report(LOG_AREA, "couldn't read rate limits", it) }.getOrDefault(emptyMap())
    tracker.restoreRateLimits(stored)
    scope.launch {
        var written = stored
        tracker.outages.collect {
            val holds = tracker.rateLimits()
            if (!holds.worthWritingOver(written)) return@collect
            runCatchingExceptionsPreservingCancellation { store.write(file, holds, HOLDS) }
                .onSuccess { written = holds }
                .onFailure { Diagnostics.report(LOG_AREA, "couldn't save rate limits", it) }
        }
    }
}

private fun Map<String, RateLimit>.worthWritingOver(written: Map<String, RateLimit>): Boolean =
    keys != written.keys || any { (host, hold) ->
        val saved = written.getValue(host)
        hold.coversSubdomains != saved.coversSubdomains || hold.untilEpochMs - saved.untilEpochMs !in 0 until MIN_EXTENSION_MS
    }

private const val LOG_AREA = "rate-limits"
private const val MIN_EXTENSION_MS = 60_000L
private val HOLDS = MapSerializer(String.serializer(), serializer<RateLimit>())
