package com.theoriacodex.app.di

import com.theoriacodex.data.storage.AtomicJsonFileStore
import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.sources.http.HostOutageTracker
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

internal class PersistedRateLimits(
    private val file: File,
    private val tracker: HostOutageTracker,
    private val scope: CoroutineScope,
    private val store: AtomicJsonFileStore = AtomicJsonFileStore(),
) {
    val restoring: Job = scope.launch { restoreThenFollow() }

    private suspend fun restoreThenFollow() {
        val stored = runCatchingExceptionsPreservingCancellation {
            store.read(file, emptyMap(), HOLDS, LOG_AREA) { Diagnostics.report(LOG_AREA, "set aside unreadable rate limits") }
        }.getOrDefault(emptyMap())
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

    private fun Map<String, Long>.worthWritingOver(written: Map<String, Long>): Boolean =
        keys != written.keys || any { (host, until) -> written.getValue(host).let { until < it || until - it >= MIN_EXTENSION_MS } }

    private companion object {
        const val LOG_AREA = "rate-limits"
        const val MIN_EXTENSION_MS = 60_000L
        val HOLDS = MapSerializer(String.serializer(), Long.serializer())
    }
}
