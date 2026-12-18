package com.theoriacodex.data.storage

import kotlin.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

suspend fun <T> withDataStoreScope(
    closeTimeout: Duration = DATASTORE_CLOSE_TIMEOUT,
    block: suspend (CoroutineScope) -> T,
): T {
    val job = SupervisorJob()
    var completed = false
    try {
        return block(CoroutineScope(job + Dispatchers.IO)).also { completed = true }
    } finally {
        val closed = CompletableDeferred<Unit>()
        job.invokeOnCompletion { closed.complete(Unit) }
        job.cancel()
        val released = withContext(NonCancellable + Dispatchers.IO) { withTimeoutOrNull(closeTimeout) { closed.await() } }
        check(released != null || !completed) { "DataStore scope did not close within $closeTimeout" }
    }
}
