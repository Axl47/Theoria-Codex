package com.theoriacodex.app.network

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import okhttp3.Call

internal class CancellableCalls {
    private val calls = ConcurrentHashMap.newKeySet<Call>()

    @Volatile private var cancelled = false

    fun over(client: Call.Factory) = Call.Factory { request ->
        client.newCall(request).also { call ->
            calls += call
            if (cancelled) call.cancel()
        }
    }

    fun cancelAll() {
        cancelled = true
        calls.forEach(Call::cancel)
    }
}

internal suspend fun <T> withCancellableCalls(block: (CancellableCalls) -> T): T = coroutineScope {
    val calls = CancellableCalls()
    val scope = coroutineContext.job
    val watcher = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            if (!scope.isActive) calls.cancelAll()
        }
    }
    try {
        block(calls)
    } catch (failure: IOException) {
        ensureActive()
        throw failure
    } finally {
        watcher.cancel()
    }
}
