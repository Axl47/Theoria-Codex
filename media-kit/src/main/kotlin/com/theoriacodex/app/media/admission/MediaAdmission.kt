package com.theoriacodex.app.media.admission

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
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
    private val lock = Any()
    private val waiting = ArrayList<Waiter>()
    private val running = ArrayList<Turn>()
    private var batches = 0

    fun transfer(): AdmissionTransfer = AdmissionTransfer(this)

    fun <T> batch(block: () -> T): T {
        synchronized(lock) { batches++ }
        try {
            return block()
        } finally {
            update { batches-- }
        }
    }

    internal suspend fun <T> withTurn(transfer: AdmissionTransfer, step: suspend () -> T): T {
        currentCoroutineContext().ensureActive()
        val turn = acquire(transfer)
        try {
            currentCoroutineContext().ensureActive()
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

    internal fun <T> read(value: () -> T): T = synchronized(lock, value)

    internal fun reserve(transfer: AdmissionTransfer): Boolean {
        var reserved = false
        update {
            val busy = waiting.any { it.transfer === transfer } || running.any { it.transfer === transfer }
            reserved = !busy && transfer.currentRole() != null
            if (reserved) transfer.reservation = Waiter(transfer, Turn(transfer)).also { waiting += it }
        }
        return reserved
    }

    internal fun cancelReservation(transfer: AdmissionTransfer) = update { transfer.dropReservation() }

    private fun AdmissionTransfer.dropReservation() {
        reservation?.let(::forget)
        reservation = null
    }

    private fun forget(waiter: Waiter) {
        if (!waiting.remove(waiter)) running.remove(waiter.turn)
    }

    internal fun leave(transfer: AdmissionTransfer, consumer: AdmissionConsumer) = update {
        transfer.consumers.remove(consumer)
        if (transfer.consumers.isEmpty()) transfer.dropReservation()
    }

    internal fun update(change: () -> Unit) {
        val granted = synchronized(lock) {
            change()
            if (batches == 0) dispatch() else emptyList()
        }
        granted.forEach { waiter -> waiter.granted.complete(Unit) }
    }

    private suspend fun acquire(transfer: AdmissionTransfer): Turn {
        lateinit var waiter: Waiter
        update {
            waiter = transfer.reservation ?: Waiter(transfer, Turn(transfer)).also { waiting += it }
            transfer.reservation = null
        }
        var acquired = false
        try {
            waiter.granted.await()
            acquired = true
        } finally {
            if (!acquired) update { forget(waiter) }
        }
        return waiter.turn
    }

    private fun dispatch(): List<Waiter> {
        val onScreen = waiting.filter { waiter -> waiter.transfer.currentRole()?.onScreen == true }
        onScreen.forEach(::grant)
        val candidates = waiting.filterTo(ArrayList()) { waiter -> waiter.transfer.currentRole() != null }
        val speculative = ArrayList<Waiter>()
        while (candidates.isNotEmpty() && hasSpeculativeRoom()) {
            val next = candidates.maxBy(::rank)
            val index = candidates.indexOf(next)
            candidates.subList(0, index).forEach { overtaken -> overtaken.bypassed++ }
            candidates.removeAt(index)
            grant(next)
            speculative += next
        }
        return onScreen + speculative
    }

    private fun grant(waiter: Waiter) {
        waiting.remove(waiter)
        running += waiter.turn
    }

    private fun hasSpeculativeRoom(): Boolean {
        val speculative = running.filterNot { turn -> turn.transfer.currentRole()?.onScreen == true }
        return speculative.size < maxSpeculativeInFlight && speculative.count { turn -> !turn.leaseOver } < turns
    }

    private fun rank(waiter: Waiter): Int =
        if (waiter.bypassed >= maxBypasses) Int.MAX_VALUE else waiter.transfer.currentRole()?.ordinal ?: -1

    internal class Turn(val transfer: AdmissionTransfer) {
        var leaseOver = false
    }

    internal class Waiter(val transfer: AdmissionTransfer, val turn: Turn) {
        val granted = CompletableDeferred<Unit>()
        var bypassed = 0
    }

    companion object {
        val shared = MediaAdmission()
    }
}

class AdmissionTransfer internal constructor(private val admission: MediaAdmission) {
    internal val consumers = ArrayList<AdmissionConsumer>()
    internal var reservation: MediaAdmission.Waiter? = null

    val role: AdmissionRole? get() = admission.read(::currentRole)

    fun join(role: AdmissionRole): AdmissionConsumer =
        AdmissionConsumer(this, role).also { consumer -> admission.update { consumers += consumer } }

    suspend fun <T> withTurn(step: suspend () -> T): T = admission.withTurn(this, step)

    internal fun currentRole(): AdmissionRole? = consumers.maxOfOrNull(AdmissionConsumer::role)

    internal fun update(change: () -> Unit) = admission.update(change)

    fun reserve(): Boolean = admission.reserve(this)

    fun cancelReservation() = admission.cancelReservation(this)

    internal fun leave(consumer: AdmissionConsumer) = admission.leave(this, consumer)
}

class AdmissionConsumer internal constructor(private val transfer: AdmissionTransfer, role: AdmissionRole) : AutoCloseable {
    @Volatile private var current = role

    var role: AdmissionRole
        get() = current
        set(value) = transfer.update { current = value }

    override fun close() = transfer.leave(this)
}

const val MEDIA_ADMISSION_TURNS = 2
const val MEDIA_ADMISSION_MAX_SPECULATIVE_IN_FLIGHT = 4
const val MEDIA_ADMISSION_STEP_LEASE_MS = 4_000L
const val MEDIA_ADMISSION_MAX_BYPASSES = 3
