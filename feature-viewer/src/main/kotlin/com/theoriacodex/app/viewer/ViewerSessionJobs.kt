package com.theoriacodex.app.viewer

import com.theoriacodex.domain.coroutines.launchRecorded
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

internal fun <K : Any> CoroutineScope.launchSessionJob(
    lock: Any,
    jobs: MutableMap<K, Job>,
    key: K,
    undispatched: Boolean = false,
    block: suspend CoroutineScope.() -> Unit,
): Job =
    synchronized(lock) {
        launchRecorded(
            record = { job ->
                jobs.put(key, job)?.cancel()
                job.invokeOnCompletion { synchronized(lock) { jobs.remove(key, job) } }
            },
            undispatched = undispatched,
            block = block,
        )
    }
