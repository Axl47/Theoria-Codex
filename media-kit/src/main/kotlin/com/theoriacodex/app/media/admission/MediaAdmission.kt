package com.theoriacodex.app.media.admission

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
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
    private val leases: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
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
                    transfer.withTurn(step = step)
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

    internal suspend fun <T> withTurn(transfer: AdmissionTransfer, reservation: AdmissionReservation?, step: suspend () -> T): T {
        currentCoroutineContext().ensureActive()
        val turn = acquire(transfer, reservation)
        try {
            currentCoroutineContext().ensureActive()
            return step()
        } finally {
            update { remove(turn) }
        }
    }

    internal fun <T> read(value: () -> T): T = synchronized(lock, value)

    internal val idle: Boolean get() = read { waiting.isEmpty() && running.isEmpty() }

    internal fun reserve(transfer: AdmissionTransfer, owner: Job?): AdmissionReservation? {
        var reservation: AdmissionReservation? = null
        update {
            if (transfer.reservation?.waiter?.turn?.abandoned == true) transfer.dropReservation()
            val busy = waiting.any { it.transfer === transfer && !it.turn.abandoned } || running.any { it.transfer === transfer && !it.abandoned }
            if (!busy && owner?.isCancelled != true && transfer.currentRole() != null) {
                val waiter = Waiter(transfer, Turn(transfer).also { it.job = owner }).also { waiting += it }
                reservation = AdmissionReservation(this, waiter).also { transfer.reservation = it }
            }
        }
        return reservation
    }

    internal fun cancel(reservation: AdmissionReservation) = update {
        val transfer = reservation.waiter.transfer
        if (transfer.reservation === reservation) transfer.dropReservation()
    }

    internal fun claim(transfer: AdmissionTransfer): AdmissionReservation? = synchronized(lock) {
        val held = transfer.reservation?.takeUnless { it.waiter.turn.abandoned } ?: return null
        held.waiter.turn.job = null
        AdmissionReservation(this, held.waiter).also { transfer.reservation = it }
    }

    internal fun bind(reservation: AdmissionReservation, owner: Job) = synchronized(lock) {
        if (reservation.waiter.transfer.reservation === reservation) reservation.waiter.turn.job = owner
    }

    private fun AdmissionTransfer.dropReservation() {
        reservation?.waiter?.let(::forget)
        reservation = null
    }

    private fun forget(waiter: Waiter) {
        if (!waiting.remove(waiter)) remove(waiter.turn)
    }

    private fun remove(turn: Turn) {
        running.remove(turn)
        turn.lease?.cancel()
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
        running.filter { turn -> turn.transfer === transfer && turn.abandoned }.forEach(::remove)
        waiting.removeAll { waiter -> waiter.transfer === transfer && waiter.turn.abandoned }
        if (transfer.reservation?.waiter?.turn?.abandoned == true) transfer.dropReservation()
    }

    private suspend fun acquire(transfer: AdmissionTransfer, reservation: AdmissionReservation?): Turn {
        val job = currentCoroutineContext()[Job]
        lateinit var waiter: Waiter
        update {
            val reserved = reservation?.takeIf { it === transfer.reservation }?.waiter
            if (reserved != null) transfer.reservation = null
            waiter = (reserved ?: Waiter(transfer, Turn(transfer)).also { waiting += it }).also { it.turn.job = job }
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
        waiter.turn.lease = leases.launch {
            delay(stepLeaseMs)
            update { waiter.turn.leaseOver = true }
        }
    }

    private fun hasSpeculativeRoom(): Boolean {
        val speculative = running.filterNot { turn -> turn.transfer.currentRole()?.onScreen == true }
        return speculative.size < maxSpeculativeInFlight && speculative.count { turn -> !turn.leaseOver } < turns
    }

    private fun rank(waiter: Waiter): Int =
        if (waiter.bypassed >= maxBypasses) Int.MAX_VALUE else waiter.transfer.currentRole()?.ordinal ?: -1

    internal class Turn(val transfer: AdmissionTransfer) {
        var leaseOver = false
        var lease: Job? = null
        var job: Job? = null
        val abandoned: Boolean get() = job?.isCancelled == true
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
    internal var reservation: AdmissionReservation? = null

    val role: AdmissionRole? get() = admission.read(::currentRole)

    internal val joined: Boolean get() = admission.read { consumers.isNotEmpty() }

    fun join(role: AdmissionRole): AdmissionConsumer =
        AdmissionConsumer(this, role).also { consumer -> admission.update { consumers += consumer } }

    suspend fun <T> withTurn(reservation: AdmissionReservation? = null, step: suspend () -> T): T = admission.withTurn(this, reservation, step)

    internal fun currentRole(): AdmissionRole? = consumers.filter { it.counts() }.maxOfOrNull(AdmissionConsumer::role)

    internal fun update(change: () -> Unit) = admission.update(change)

    fun reserve(owner: Job? = null): AdmissionReservation? = admission.reserve(this, owner)

    fun releaseAbandoned() = admission.releaseAbandoned(this)

    internal fun claimReservation(): AdmissionReservation? = admission.claim(this)

    internal fun leave(consumer: AdmissionConsumer) = admission.leave(this, consumer)
}

class AdmissionReservation internal constructor(private val admission: MediaAdmission, internal val waiter: MediaAdmission.Waiter) {
    fun cancel() = admission.cancel(this)

    internal fun bind(owner: Job) = admission.bind(this, owner)
}

class AdmissionConsumer internal constructor(private val transfer: AdmissionTransfer, role: AdmissionRole) : AutoCloseable {
    @Volatile private var current = role
    @Volatile internal var counts: () -> Boolean = { true }

    var role: AdmissionRole
        get() = current
        set(value) = transfer.update { current = value }

    override fun close() = transfer.leave(this)
}

const val MEDIA_ADMISSION_TURNS = 2
const val MEDIA_ADMISSION_MAX_SPECULATIVE_IN_FLIGHT = 4
const val MEDIA_ADMISSION_STEP_LEASE_MS = 4_000L
const val MEDIA_ADMISSION_MAX_BYPASSES = 3
