package com.theoriacodex.app.viewer

import com.theoriacodex.sources.http.HostOutageTracker
import com.theoriacodex.sources.http.heldHost
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex

internal class UgoiraHoldProbe {
    private val turn = Mutex()
    private val passes = MutableStateFlow(0L)

    fun <T> reloadingAfterHolds(
        outages: HostOutageTracker?,
        onScreen: Flow<Boolean>,
        load: () -> Flow<Result<T>>,
    ): Flow<Result<T>> = flow {
        var since: Long? = null
        while (true) {
            val waited = since
            val probing = waited != null && enter(waited, onScreen)
            var held: String? = null
            var answered = !probing
            try {
                load().collect { result ->
                    held = result.exceptionOrNull()?.heldHost
                    if (!answered) {
                        answered = true
                        leave(passed = held == null)
                    }
                    emit(result)
                }
            } finally {
                if (!answered) leave(passed = false)
            }
            val tracker = outages ?: return@flow
            since = passes.value
            tracker.awaitRateLimitLifted(held ?: return@flow) { since = passes.value }
        }
    }

    private suspend fun enter(since: Long, onScreen: Flow<Boolean>): Boolean {
        combine(passes, onScreen) { count, shown -> count != since || shown }.first { it }
        if (passes.value != since) return false
        turn.lock()
        if (passes.value == since) return true
        turn.unlock()
        return false
    }

    private fun leave(passed: Boolean) {
        if (passed) passes.update { it + 1 }
        turn.unlock()
    }
}
