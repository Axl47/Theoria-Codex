package com.theoriacodex.extensionhost

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope

internal fun endTheProcess(error: Throwable) {
    val thread = Thread.currentThread()
    thread.uncaughtExceptionHandler.uncaughtException(thread, error)
}

internal class ExtensionWork(internal val fatal: (Throwable) -> Unit, private val clock: () -> Long) {
    suspend fun <T : Any> limited(
        lane: CoroutineScope,
        runMs: Long,
        waitMs: Long = runMs,
        ends: (Throwable) -> Boolean = Throwable::endsTheProcess,
        block: suspend () -> T,
    ): T? = abandonAfter(runMs, waitMs, lane, clock) { guarded(ends) { block() } }

    @Suppress("TooGenericExceptionCaught")
    inline fun <T> guarded(noinline ends: (Throwable) -> Boolean = Throwable::endsTheProcess, block: () -> T): T = try {
        block()
    } catch (error: Throwable) {
        error.fatalCause(ends)?.let(fatal)
        throw error
    }
}

internal fun Throwable.fatalCause(ends: (Throwable) -> Boolean = Throwable::endsTheProcess): Throwable? =
    generateSequence(this) { it.cause }.take(MAX_CAUSES).takeWhile { it !is CancellationException }.firstOrNull(ends)

private const val MAX_CAUSES = 16
