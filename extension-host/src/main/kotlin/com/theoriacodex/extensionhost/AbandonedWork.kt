package com.theoriacodex.extensionhost

import java.util.concurrent.TimeUnit
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ThreadContextElement
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

internal suspend fun <T : Any> abandonAfter(
    runMs: Long,
    waitMs: Long,
    scope: CoroutineScope,
    clock: () -> Long = System::nanoTime,
    block: suspend () -> T,
): T? {
    val interrupter = Interrupter(scope.coroutineContext[ContinuationInterceptor])
    val started = CompletableDeferred<Long>()
    val finished = CompletableDeferred<Long>()
    val work = scope.async(interrupter) {
        started.complete(clock())
        try {
            block()
        } finally {
            finished.complete(clock())
        }
    }
    work.invokeOnCompletion {
        val now = clock()
        started.complete(now)
        finished.complete(now)
    }
    try {
        val startedAt = withTimeoutOrNull(waitMs) { started.await() } ?: return null
        val limitNanos = TimeUnit.MILLISECONDS.toNanos(runMs)
        if (finished.isCompleted && finished.await() - startedAt <= limitNanos) return work.await()
        val remainingNanos = limitNanos - (clock() - startedAt)
        val result = if (remainingNanos > 0) {
            withTimeoutOrNull((remainingNanos + 999_999L) / 1_000_000L) { work.await() }
        } else {
            null
        } ?: return null
        return result.takeIf { finished.await() - startedAt <= limitNanos }
    } finally {
        if (!work.isCompleted) {
            interrupter.stop()
            work.cancel()
        }
    }
}

private class Interrupter(private val workers: ContinuationInterceptor?) : ThreadContextElement<Boolean>, AbstractCoroutineContextElement(Interrupter) {
    companion object Key : CoroutineContext.Key<Interrupter>

    private val running = HashMap<Thread, Int>()

    private var stopped = false

    @Synchronized
    override fun updateThreadContext(context: CoroutineContext): Boolean {
        if (context[ContinuationInterceptor] !== workers) return false
        val thread = Thread.currentThread()
        running[thread] = (running[thread] ?: 0) + 1
        if (stopped) thread.interrupt()
        return true
    }

    @Synchronized
    override fun restoreThreadContext(context: CoroutineContext, oldState: Boolean) {
        if (!oldState) return
        val thread = Thread.currentThread()
        val left = (running[thread] ?: 1) - 1
        if (left > 0) {
            running[thread] = left
            return
        }
        running -= thread
        if (stopped) Thread.interrupted()
    }

    @Synchronized
    fun stop() {
        stopped = true
        running.keys.forEach(Thread::interrupt)
    }
}
