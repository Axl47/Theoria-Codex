package com.theoriacodex.sources.http

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class RequestPacer(
    private val minIntervalMs: Long,
    private val monotonicMs: () -> Long = { System.nanoTime() / NANOS_PER_MILLI },
) {
    private val mutex = Mutex()
    private var lastTurnAtMs: Long? = null

    suspend fun awaitTurn() = mutex.withLock {
        lastTurnAtMs?.let { last ->
            val waitMs = (minIntervalMs - (monotonicMs() - last)).coerceIn(0L, minIntervalMs)
            if (waitMs > 0L) delay(waitMs)
        }
        lastTurnAtMs = monotonicMs()
    }
}

private const val NANOS_PER_MILLI = 1_000_000L
