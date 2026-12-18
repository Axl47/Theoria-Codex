package com.theoriacodex.app.di

import com.theoriacodex.data.storage.AtomicJsonFileStore
import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.sources.http.HostOutageTracker
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

internal class PersistedRateLimits(
    private val file: File,
    private val tracker: HostOutageTracker,
    private val scope: CoroutineScope,
    private val store: AtomicJsonFileStore = AtomicJsonFileStore(),
) {
    private val restored = scope.async { restoreThenFollow() }

    suspend fun awaitRestored() = restored.await()

    private suspend fun restoreThenFollow() {
        val stored = runCatchingExceptionsPreservingCancellation {
            store.read(file, emptyMap(), HOLDS, LOG_AREA) { Diagnostics.report(LOG_AREA, "set aside unreadable rate limits") }
        }.getOrDefault(emptyMap())
        tracker.restoreRateLimits(stored)
        scope.launch {
            var written = stored
            tracker.outages.map { tracker.rateLimits() }.distinctUntilChanged().collect { holds ->
                if (holds == written) return@collect
                runCatchingExceptionsPreservingCancellation { store.write(file, holds, HOLDS) }
                    .onSuccess { written = holds }
                    .onFailure { Diagnostics.report(LOG_AREA, "couldn't save rate limits", it) }
            }
        }
    }

    private companion object {
        const val LOG_AREA = "rate-limits"
        val HOLDS = MapSerializer(String.serializer(), Long.serializer())
    }
}
