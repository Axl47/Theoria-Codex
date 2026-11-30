package com.theoriacodex.app.media.admission

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class AdmissionRole {
    DISTANT_PREFETCH,
    NEXT_SWIPE,
    VISIBLE_CARD,
    ACTIVE,
    ;

    val onScreen: Boolean get() = this >= VISIBLE_CARD
}

class MediaAdmission(
    private val turns: Int = MEDIA_ADMISSION_TURNS,
    private val maxSpeculativeInFlight: Int = MEDIA_ADMISSION_MAX_SPECULATIVE_IN_FLIGHT,
    private val stepLeaseMs: Long = MEDIA_ADMISSION_STEP_LEASE_MS,
    private val maxBypasses: Int = MEDIA_ADMISSION_MAX_BYPASSES,
) {
    internal val lock = Any()
    private val waiting = ArrayList<Waiter>()
    private val running = ArrayList<Turn>()

    fun transfer(): AdmissionTransfer = AdmissionTransfer(this)

    fun assign(roles: Map<AdmissionConsumer, AdmissionRole>) {
        require(roles.keys.all { consumer -> consumer.transfer.admission === this })
        update { roles.forEach { (consumer, role) -> consumer.currentRole = role } }
    }

    internal suspend fun <T> withTurn(transfer: AdmissionTransfer, step: suspend () -> T): T {
        val turn = acquire(transfer)
        try {
            return coroutineScope {
                val lease = launch {
                    delay(stepLeaseMs)
                    update { turn.leaseOver = true }
                }
                try {
                    step()
                } finally {
                    lease.cancel()
                }
            }
        } finally {
            update { running.remove(turn) }
        }
    }

    internal fun update(change: () -> Unit) {
        val granted = synchronized(lock) {
            change()
            dispatch()
        }
        granted.forEach { waiter -> waiter.granted.complete(Unit) }
    }

    private suspend fun acquire(transfer: AdmissionTransfer): Turn {
        val waiter = Waiter(transfer, Turn(transfer))
        update { waiting += waiter }
        var acquired = false
        try {
            waiter.granted.await()
            acquired = true
        } finally {
            if (!acquired) update { if (!waiting.remove(waiter)) running.remove(waiter.turn) }
        }
        return waiter.turn
    }

    private fun dispatch(): List<Waiter> {
        val granted = waiting.filter { waiter -> waiter.transfer.currentRole().onScreen }
        granted.forEach(::grant)
        val speculative = ArrayList<Waiter>()
        while (waiting.isNotEmpty() && hasSpeculativeRoom()) {
            val next = waiting.maxBy(::rank)
            val index = waiting.indexOf(next)
            waiting.subList(0, index).forEach { overtaken -> overtaken.bypassed++ }
            grant(next)
            speculative += next
        }
        return granted + speculative
    }

    private fun grant(waiter: Waiter) {
        waiting.remove(waiter)
        running += waiter.turn
    }

    private fun hasSpeculativeRoom(): Boolean {
        val speculative = running.filterNot { turn -> turn.transfer.currentRole().onScreen }
        return speculative.size < maxSpeculativeInFlight && speculative.count { turn -> !turn.leaseOver } < turns
    }

    private fun rank(waiter: Waiter): Int =
        if (waiter.bypassed >= maxBypasses) Int.MAX_VALUE else waiter.transfer.currentRole().ordinal

    private class Turn(val transfer: AdmissionTransfer) {
        var leaseOver = false
    }

    private class Waiter(val transfer: AdmissionTransfer, val turn: Turn) {
        val granted = CompletableDeferred<Unit>()
        var bypassed = 0
    }

    companion object {
        val shared = MediaAdmission()
    }
}

class AdmissionTransfer internal constructor(internal val admission: MediaAdmission) {
    private val consumers = ArrayList<AdmissionConsumer>()

    val role: AdmissionRole get() = synchronized(admission.lock) { currentRole() }

    fun join(role: AdmissionRole): AdmissionConsumer =
        AdmissionConsumer(this, role).also { consumer -> admission.update { consumers += consumer } }

    suspend fun <T> withTurn(step: suspend () -> T): T = admission.withTurn(this, step)

    internal fun currentRole(): AdmissionRole = consumers.maxOfOrNull(AdmissionConsumer::currentRole) ?: AdmissionRole.DISTANT_PREFETCH

    internal fun leave(consumer: AdmissionConsumer) = admission.update { consumers.remove(consumer) }
}

class AdmissionConsumer internal constructor(val transfer: AdmissionTransfer, role: AdmissionRole) : AutoCloseable {
    @Volatile internal var currentRole = role

    var role: AdmissionRole
        get() = currentRole
        set(value) = transfer.admission.update { currentRole = value }

    override fun close() = transfer.leave(this)
}

const val MEDIA_ADMISSION_TURNS = 2
const val MEDIA_ADMISSION_MAX_SPECULATIVE_IN_FLIGHT = 4
const val MEDIA_ADMISSION_STEP_LEASE_MS = 4_000L
const val MEDIA_ADMISSION_MAX_BYPASSES = 3
