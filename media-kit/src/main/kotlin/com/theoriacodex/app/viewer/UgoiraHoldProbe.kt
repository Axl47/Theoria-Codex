package com.theoriacodex.app.viewer

import com.theoriacodex.sources.http.HostOutageTracker
import com.theoriacodex.sources.http.HostUnavailableException
import com.theoriacodex.sources.http.rateLimitHold
import kotlinx.coroutines.delay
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

    @Volatile var asking = false
        private set

    fun <T> reloadingAfterHolds(
        outages: HostOutageTracker?,
        onScreen: Flow<Boolean>,
        load: () -> Flow<Result<T>>,
    ): Flow<Result<T>> = flow {
        var since: Long? = null
        while (true) {
            val waited = since
            var probing = waited != null && enter(waited, onScreen)
            var held: HostUnavailableException? = null
            try {
                load().collect { result ->
                    held = result.exceptionOrNull()?.rateLimitHold
                    if (probing && held == null) {
                        probing = false
                        leave(passed = true)
                    }
                    emit(result)
                }
                held?.takeIf { probing }?.awaitNextAsk()
            } finally {
                if (probing) leave(passed = false)
            }
            val tracker = outages ?: return@flow
            since = passes.value
            tracker.awaitRateLimitLifted(held?.host ?: return@flow) { since = passes.value }
        }
    }

    private suspend fun enter(since: Long, onScreen: Flow<Boolean>): Boolean {
        combine(passes, onScreen) { count, shown -> count != since || shown }.first { it }
        if (passes.value != since) return false
        turn.lock()
        if (passes.value == since) {
            asking = true
            return true
        }
        turn.unlock()
        return false
    }

    private suspend fun HostUnavailableException.awaitNextAsk() = delay(maxOf(LONGEST_RETRY_MS, retryAfterMs ?: 0L))

    private fun leave(passed: Boolean) {
        asking = false
        if (passed) passes.update { it + 1 }
        turn.unlock()
    }
}
