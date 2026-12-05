package com.theoriacodex.extensionhost

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ThreadContextElement
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

internal suspend fun <T : Any> abandonAfter(limitMs: Long, scope: CoroutineScope, block: suspend () -> T): T? {
    val interrupter = Interrupter()
    val started = CompletableDeferred<Unit>()
    val work = scope.async(interrupter) {
        started.complete(Unit)
        block()
    }
    work.invokeOnCompletion { started.complete(Unit) }
    try {
        started.await()
        return withTimeoutOrNull(limitMs) { work.await() }
    } finally {
        work.cancel()
        interrupter.stop()
    }
}

private class Interrupter : ThreadContextElement<Unit>, AbstractCoroutineContextElement(Interrupter) {
    companion object Key : CoroutineContext.Key<Interrupter>

    private val running = HashMap<Thread, Int>()

    private var stopped = false

    @Synchronized
    override fun updateThreadContext(context: CoroutineContext) {
        val thread = Thread.currentThread()
        running[thread] = (running[thread] ?: 0) + 1
        if (stopped) thread.interrupt()
    }

    @Synchronized
    override fun restoreThreadContext(context: CoroutineContext, oldState: Unit) {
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
