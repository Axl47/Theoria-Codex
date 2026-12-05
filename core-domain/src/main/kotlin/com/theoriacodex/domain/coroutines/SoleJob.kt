package com.theoriacodex.domain.coroutines

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

class SoleJob(private val scope: CoroutineScope) {
    private val lock = Any()
    private var job: Job? = null

    val isBusy: Boolean get() = synchronized(lock) { job.busy }

    fun launchIfIdle(block: suspend CoroutineScope.() -> Unit) {
        val next = synchronized(lock) {
            if (job.busy) return
            scope.launch(start = CoroutineStart.LAZY, block = block).also { job = it }
        }
        next.start()
    }

    fun launchReplacing(block: suspend CoroutineScope.() -> Unit) {
        scope.launchRecorded(record = { next -> synchronized(lock) { job.also { job = next } }?.cancel() }, block = block)
    }

    fun cancel() {
        synchronized(lock) { job }?.cancel()
    }

    private val Job?.busy: Boolean get() = this != null && !isCompleted && !isCancelled
}

fun CoroutineScope.launchRecorded(
    record: (Job) -> Unit,
    undispatched: Boolean = false,
    block: suspend CoroutineScope.() -> Unit,
): Job {
    if (undispatched) {
        return launch(start = CoroutineStart.UNDISPATCHED) {
            record(coroutineContext.job)
            block()
        }
    }
    return launch(start = CoroutineStart.LAZY, block = block).also { next ->
        record(next)
        next.start()
    }
}
