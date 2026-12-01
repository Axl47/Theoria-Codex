package com.theoriacodex.app.media.spool

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class SpoolKeyLocks {
    private val slots = HashMap<String, Slot>()

    suspend fun <T> withLock(key: String, block: suspend () -> T): T {
        val slot = enter(key)
        try {
            return slot.mutex.withLock { block() }
        } finally {
            leave(key, slot)
        }
    }

    fun tryLock(key: String): SpoolKeyHold? {
        val slot = enter(key)
        if (slot.mutex.tryLock()) return SpoolKeyHold { unlock(key, slot) }
        leave(key, slot)
        return null
    }

    fun idle(key: String): Boolean = synchronized(slots) { key !in slots }

    fun busy(): Set<String> = synchronized(slots) { slots.keys.toSet() }

    fun held(): Set<String> = synchronized(slots) { slots.filterValues { it.mutex.isLocked }.keys.toSet() }

    private fun unlock(key: String, slot: Slot) {
        slot.mutex.unlock()
        leave(key, slot)
    }

    private fun enter(key: String): Slot = synchronized(slots) { slots.getOrPut(key, ::Slot).also { it.users++ } }

    private fun leave(key: String, slot: Slot) = synchronized(slots) {
        if (--slot.users == 0) slots.remove(key, slot)
    }

    private class Slot {
        val mutex = Mutex()
        var users = 0
    }
}

internal fun interface SpoolKeyHold {
    fun release()
}
