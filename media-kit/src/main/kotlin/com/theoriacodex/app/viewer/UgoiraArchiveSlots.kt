package com.theoriacodex.app.viewer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

internal enum class UgoiraArchivePriority {
    PREFETCH,
    VISIBLE_CARD,
    ACTIVE_VIEWER,
}

internal fun UgoiraSizeBucket.archivePriority(): UgoiraArchivePriority = when (this) {
    UgoiraSizeBucket.CARD -> UgoiraArchivePriority.VISIBLE_CARD
    UgoiraSizeBucket.VIEWER, UgoiraSizeBucket.EXPORT -> UgoiraArchivePriority.ACTIVE_VIEWER
}

internal class UgoiraArchiveSlots(permits: Int) {
    private val lock = Any()
    private var available = permits
    private val waiting = ArrayList<Waiter>()

    suspend fun <T> withSlot(priority: () -> UgoiraArchivePriority, block: suspend () -> T): T {
        acquire(priority)
        try {
            return block()
        } finally {
            release()
        }
    }

    private suspend fun acquire(priority: () -> UgoiraArchivePriority) {
        val waiter = synchronized(lock) {
            if (available > 0) {
                available--
                return
            }
            Waiter(priority).also(waiting::add)
        }
        try {
            waiter.granted.await()
        } catch (cancelled: CancellationException) {
            val alreadyGranted = synchronized(lock) { !waiting.remove(waiter) }
            if (alreadyGranted) release()
            throw cancelled
        }
    }

    private fun release() {
        val next = synchronized(lock) {
            val next = waiting.maxByOrNull(Waiter::rank)
            if (next == null) {
                available++
            } else {
                val index = waiting.indexOf(next)
                waiting.subList(0, index).forEach { it.bypassed++ }
                waiting.removeAt(index)
            }
            next
        }
        next?.granted?.complete(Unit)
    }

    private class Waiter(val priority: () -> UgoiraArchivePriority) {
        val granted = CompletableDeferred<Unit>()
        var bypassed = 0

        fun rank(): Int = if (bypassed >= UGOIRA_SLOT_MAX_BYPASSES) Int.MAX_VALUE else priority().ordinal
    }
}

internal const val UGOIRA_SLOT_MAX_BYPASSES = 3
