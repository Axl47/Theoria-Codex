package com.theoriacodex.app.media.admission

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
    private val strongest = MutableStateFlow<AdmissionRole?>(null)

    internal val demand: StateFlow<AdmissionRole?> = strongest

    fun transfer(): AdmissionTransfer = AdmissionTransfer(this)

    internal val waitingSteps: Int get() = read { waiting.size }

    suspend fun <T> admitted(role: StateFlow<AdmissionRole>, step: suspend () -> T): T {
        val transfer = transfer()
        val consumer = transfer.join(role.value)
        return try {
            coroutineScope {
                val follow = launch(Dispatchers.Unconfined) {
                    try {
                        role.collect { consumer.role = it }
                    } finally {
                        consumer.close()
                    }
                }
                try {
                    transfer.withTurn(step)
                } finally {
                    follow.cancel()
                }
            }
        } finally {
            consumer.close()
        }
    }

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

    internal val idle: Boolean get() = read { waiting.isEmpty() && running.isEmpty() }

    internal fun reserve(transfer: AdmissionTransfer): AdmissionReservation? {
        var reservation: AdmissionReservation? = null
        update {
            val busy = waiting.any { it.transfer === transfer } || running.any { it.transfer === transfer }
            if (!busy && transfer.currentRole() != null) {
                val waiter = Waiter(transfer, Turn(transfer)).also { waiting += it }
                transfer.reservation = waiter
                reservation = AdmissionReservation(this, waiter)
            }
        }
        return reservation
    }

    internal fun cancel(reservation: AdmissionReservation) = update {
        val transfer = reservation.waiter.transfer
        if (transfer.reservation === reservation.waiter) transfer.dropReservation()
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
            (if (batches == 0) dispatch() else emptyList()).also {
                strongest.value = (waiting.map(Waiter::transfer) + running.map(Turn::transfer)).mapNotNull { it.currentRole() }.maxOrNull()
            }
        }
        granted.forEach { waiter -> waiter.granted.complete(Unit) }
    }

    internal fun releaseAbandoned(transfer: AdmissionTransfer) = update {
        running.removeAll { turn -> turn.transfer === transfer && turn.job?.isCancelled == true }
    }

    private suspend fun acquire(transfer: AdmissionTransfer): Turn {
        val job = currentCoroutineContext()[Job]
        lateinit var waiter: Waiter
        update {
            waiter = transfer.reservation ?: Waiter(transfer, Turn(transfer)).also { waiting += it }
            waiter.turn.job = job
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
        var job: Job? = null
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

    internal fun currentRole(): AdmissionRole? = consumers.mapNotNull(AdmissionConsumer::counted).maxOrNull()

    internal fun update(change: () -> Unit) = admission.update(change)

    fun reserve(): AdmissionReservation? = admission.reserve(this)

    fun cancelReservation() = admission.cancelReservation(this)

    fun releaseAbandoned() = admission.releaseAbandoned(this)

    internal fun leave(consumer: AdmissionConsumer) = admission.leave(this, consumer)
}

class AdmissionReservation internal constructor(private val admission: MediaAdmission, internal val waiter: MediaAdmission.Waiter) {
    fun cancel() = admission.cancel(this)
}

class AdmissionConsumer internal constructor(private val transfer: AdmissionTransfer, role: AdmissionRole) : AutoCloseable {
    @Volatile private var current = role
    @Volatile private var counts: () -> Boolean = { true }

    internal val counted: AdmissionRole? get() = current.takeIf { counts() }

    internal fun countWhile(condition: () -> Boolean) {
        counts = condition
    }

    var role: AdmissionRole
        get() = current
        set(value) = transfer.update { current = value }

    override fun close() = transfer.leave(this)
}

const val MEDIA_ADMISSION_TURNS = 2
const val MEDIA_ADMISSION_MAX_SPECULATIVE_IN_FLIGHT = 4
const val MEDIA_ADMISSION_STEP_LEASE_MS = 4_000L
const val MEDIA_ADMISSION_MAX_BYPASSES = 3
