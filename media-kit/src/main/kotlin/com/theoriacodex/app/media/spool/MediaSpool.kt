package com.theoriacodex.app.media.spool

import com.theoriacodex.app.media.admission.AdmissionConsumer
import com.theoriacodex.app.media.admission.AdmissionReservation
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.AdmissionTransfer
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.media.validateOfflineMediaFile
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient

internal class MediaSpool(
    internal val directory: File,
    client: OkHttpClient,
    private val policy: SpoolPolicy = SpoolPolicy(),
    private val budget: SpoolBudget = SpoolBudget(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val stallMs: Long = SPOOL_STALL_MS,
    private val admission: MediaAdmission = MediaAdmission.shared,
    private val drainMs: Long = SPOOL_DRAIN_MS,
    private val observer: SpoolLockObserver = SpoolLockObserver.None,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val accepts: (File) -> Unit = ::validateOfflineMediaFile,
) {
    private val client = client.newBuilder()
        .readTimeout(stallMs, TimeUnit.MILLISECONDS)
        .addNetworkInterceptor { chain ->
            chain.proceed(chain.request()).let { response ->
                if (response.code == HTTP_UNAVAILABLE) response.newBuilder().removeHeader(RETRY_AFTER).build() else response
            }
        }
        .build()
    private val stateLock = Any()
    private val files = SpoolFiles(directory, policy, budget.maxAgeMs, clock)
    private val entries = mutableMapOf<String, SpoolEntry>()
    private val ops = mutableMapOf<String, KeyOp>()
    private val pauses = mutableMapOf<String, Long>()
    private var currentKeys = emptySet<String>()
    private val currentSeq = AtomicLong()
    private var appliedCurrentSeq = 0L
    private val generations = AtomicLong()
    private val transfers = mutableMapOf<String, AdmissionTransfer>()
    private val pendingSettles = AtomicInteger()
    private var retentionNeeded = false
    private var retentionRunning = false
    private val activeClears = mutableSetOf<Job>()
    private val doomed = mutableSetOf<SpoolEntry>()
    private val burials = mutableSetOf<Job>()
    private var idleSignal: CompletableDeferred<Unit>? = null

    suspend fun <T> open(
        request: SpoolRequest,
        role: AdmissionRole,
        seed: (File) -> Boolean = { false },
        hold: suspend () -> Unit = {},
        block: suspend (SpoolLease) -> T,
    ): T = open(request, MutableStateFlow(role), seed, hold, block)

    suspend fun <T> open(
        request: SpoolRequest,
        role: StateFlow<AdmissionRole>,
        seed: (File) -> Boolean = { false },
        hold: suspend () -> Unit = {},
        block: suspend (SpoolLease) -> T,
    ): T = coroutineScope {
        val (transfer, consumer) = join(request.key, role.value)
        val reservation = if (role.value.onScreen) null else transfer.reserve()
        val attached = AtomicReference<SpoolLease?>()
        val follow = launch(Dispatchers.Unconfined) {
            try {
                role.collect { value ->
                    consumer.role = value
                    attached.get()?.entry?.updateConnections()
                }
            } finally {
                consumer.close()
            }
        }
        try {
            attach(request, transfer, consumer, seed, hold, reservation, attached)
            if (attached.get()?.origin != SpoolOrigin.STARTED) reservation?.cancel()
            block(checkNotNull(attached.get()))
        } finally {
            follow.cancel()
            consumer.close()
            if (attached.get()?.origin != SpoolOrigin.STARTED) reservation?.cancel()
            release(attached)
        }
    }

    suspend fun <T> openIfComplete(request: SpoolRequest, block: suspend (SpoolLease) -> T): T? {
        val (transfer, consumer) = join(request.key, AdmissionRole.DISTANT_PREFETCH)
        val attached = AtomicReference<SpoolLease?>()
        return try {
            attach(request, transfer, consumer, { false }, {}, null, attached, look = true)
            attached.get()?.let { block(it) }
        } finally {
            consumer.close()
            release(attached)
        }
    }

    suspend fun markCurrent(keys: Collection<String>) {
        val seq = currentSeq.incrementAndGet()
        val target = keys.toSet()
        withContext(io) {
            locked(SpoolLockSite.CURRENT) {
                if (seq >= appliedCurrentSeq) {
                    appliedCurrentSeq = seq
                    currentKeys = target
                }
            }
        }
    }

    suspend fun discard(entry: SpoolEntry, transferId: Long) {
        currentCoroutineContext().ensureActive()
        val callerJob = currentCoroutineContext()[Job]
        withContext(io) { locked(SpoolLockSite.DISCARD) { requestDiscardLocked(entry, transferId, callerJob) } }?.job?.join()
    }

    suspend fun clear() {
        currentCoroutineContext().ensureActive()
        val callerJob = currentCoroutineContext()[Job]
        val job = withContext(io) { startClear(callerJob) }
        currentCoroutineContext().ensureActive()
        job?.join()
    }

    internal fun audit(): SpoolAudit = enterStateLock {
        SpoolAudit(
            entries = entries.toMap(),
            ops = ops.mapValues { (_, op) -> op.kind.name },
            opEntries = ops.mapValues { (_, op) -> op.entry },
            waiters = ops.mapValues { (_, op) -> op.waiters.size },
            doomed = doomed.size,
            retentionIdle = pendingSettles.get() == 0 && !retentionRunning && !retentionNeeded,
            activeClears = activeClears.size,
            roles = synchronized(transfers) { transfers.mapValues { (_, transfer) -> transfer.role } },
        )
    }

    internal suspend fun awaitQuiescent() {
        while (true) {
            val wait = enterStateLock {
                if (isQuiescentLocked()) null else idleSignal ?: CompletableDeferred<Unit>().also { idleSignal = it }
            } ?: return
            wait.await()
        }
    }

    internal fun <T> withStateLockForTest(block: () -> T): T = locked(SpoolLockSite.AUDIT, block)

    suspend fun byteCount(): Long = withContext(Dispatchers.IO) { files.byteCount() }

    fun knownKeys(): Set<String> = locked(SpoolLockSite.KNOWN) { knownKeysLocked(files.onDisk(::doomedOwnsLocked).map(files::keyOf)) }

    private fun knownKeysLocked(diskKeys: Collection<String>): Set<String> = entries.keys + ops.keys + diskKeys

    private fun join(key: String, role: AdmissionRole): Pair<AdmissionTransfer, AdmissionConsumer> = synchronized(transfers) {
        transfers.getOrPut(key, admission::transfer).let { transfer -> transfer to transfer.join(role) }
    }

    private suspend fun release(attached: AtomicReference<SpoolLease?>) = withContext(io + NonCancellable) {
        val lease = attached.get()
        if (lease != null) detach(lease) else enterStateLock { pruneTransfersLocked() }
    }

    private suspend fun attach(
        request: SpoolRequest,
        transfer: AdmissionTransfer,
        consumer: AdmissionConsumer,
        seed: (File) -> Boolean,
        hold: suspend () -> Unit,
        reservation: AdmissionReservation?,
        attached: AtomicReference<SpoolLease?>,
        look: Boolean = false,
    ) = withContext(io) {
        currentCoroutineContext().ensureActive()
        val callerJob = currentCoroutineContext()[Job]
        val asked = System.nanoTime()
        val pending = locked(SpoolLockSite.ATTACH) {
            enqueueOrAttachLocked(PendingAttach(request, transfer, consumer, seed, hold, reservation, attached, callerJob, look))
        }
        if (pending != null) {
            try {
                pending.done.await()
                currentCoroutineContext().ensureActive()
            } finally {
                enterStateLock {
                    pending.left = true
                    ops[request.key]?.waiters?.remove(pending)
                }
                observer.locked(SpoolLockSite.KEY, System.nanoTime() - asked, 0L)
            }
        } else {
            currentCoroutineContext().ensureActive()
        }
    }

    private fun enqueueOrAttachLocked(waiter: PendingAttach): PendingAttach? {
        if (waiter.callerJob?.isActive == false) return null
        val activeOp = ops[waiter.request.key]
        if (activeOp != null) {
            activeOp.waiters += waiter
            return waiter
        }
        return if (admitLocked(waiter.request.key, listOf(waiter))) null else waiter
    }

    private fun admitLocked(key: String, waiters: List<PendingAttach>): Boolean {
        val current = entries[key]
        if (current?.rejection?.let { startDiscardLocked(current, it, waiters.toMutableList()) } != null) return false
        if (current != null && !current.state.value.outcome.failed() && !stale(current)) {
            attachWaitersLocked(current, waiters)
            return true
        }
        if (waiters.all { it.look } && (current != null || !files.inherits(key))) {
            waiters.forEach { it.done.complete(Unit) }
            return true
        }
        val replaced = current?.also { entries.remove(key, it) }
        if (replaced != null && replaced.leases.value.isNotEmpty()) doomed += replaced
        val replacedDriver = replaced?.takeDriverLocked()
        startPrepareLocked(waiters.first(), replaced, replacedDriver, waiters.toMutableList())
        return false
    }

    private fun attachWaitersLocked(entry: SpoolEntry, waiters: List<PendingAttach>) {
        waiters.forEach { waiter ->
            if (!waiter.look || entry.finalFile.value != null) registerLocked(entry, waiter)
            waiter.done.complete(Unit)
        }
    }

    private fun startClear(callerJob: Job?): Job? = locked(SpoolLockSite.CLEAR) {
        if (callerJob?.isActive == false) return@locked null
        val published = entries.filterValues { it.finalFile.value != null }.keys
        files.forgetInherited()
        val byKey = files.onDisk(::doomedOwnsLocked).groupBy(files::keyOf)
        val known = knownKeysLocked(byKey.keys)
        val deletions = ArrayList<Job>(burials)
        val busy = ArrayList<Pair<String, KeyOp>>()
        known.forEach { key ->
            val existingOp = ops[key]
            if (existingOp != null) {
                busy += key to existingOp
            } else if (entries[key]?.state?.value?.held != true) {
                val entry = entries.remove(key)
                deletions += startPurgeLocked(key, entry, byKey[key].orEmpty().takeIf { entry == null || key in published }).job
            }
        }
        if (deletions.isEmpty() && busy.isEmpty()) return@locked null
        lateinit var clearJob: Job
        clearJob = scope.launch(Dispatchers.IO, CoroutineStart.ATOMIC) {
            try {
                awaitClearBusy(busy)
                deletions.joinAll()
            } finally {
                enterStateLock {
                    activeClears -= clearJob
                    pruneTransfersLocked()
                    notifyIfQuiescentLocked()
                }
            }
        }
        activeClears += clearJob
        clearJob
    }

    private suspend fun awaitClearBusy(busy: List<Pair<String, KeyOp>>) = coroutineScope {
        busy.forEach { (key, snapshotOp) ->
            launch {
                snapshotOp.job.join()
                if (snapshotOp.kind == KeyOpKind.PURGE) return@launch
                var decisions = 0
                do {
                    val (next, discarding) = locked(SpoolLockSite.CLEAR) { clearDecisionLocked(key) }
                    next?.join()
                } while (discarding && ++decisions < CLEAR_DECISIONS)
            }
        }
    }

    private fun clearDecisionLocked(key: String): Pair<Job?, Boolean> {
        val currentOp = ops[key]
        return when {
            currentOp?.kind == KeyOpKind.DISCARD -> currentOp.job to true
            currentOp != null -> currentOp.job.takeIf { currentOp.kind == KeyOpKind.PURGE } to false
            entries[key]?.state?.value?.held == true -> null to false
            else -> startPurgeLocked(key, entries.remove(key)).job to false
        }
    }

    private fun registerLocked(entry: SpoolEntry, waiter: PendingAttach) {
        val starts = entry.state.value.outcome == null && entry.transfer?.isActive != true
        val origin = when {
            entry.state.value.outcome == SpoolOutcome.Complete -> SpoolOrigin.COMPLETE
            starts -> SpoolOrigin.STARTED
            else -> SpoolOrigin.JOINED
        }
        val lease = SpoolLease(entry, waiter.consumer, waiter.hold, origin, waiter.look, ::discard)
        entry.update(SpoolState::attach)
        entry.leases.update { it + lease }
        waiter.attached.set(lease)
        if (!waiter.look) entry.lastUsed = clock()
        entry.updateConnections()
        if (starts) {
            val reservation = waiter.reservation
            entry.transfer = scope.launch(start = CoroutineStart.ATOMIC) { SpoolTransfer(entry, client, reservation, stallMs, ::settle).run() }
        }
    }

    private suspend fun detach(lease: SpoolLease) {
        val entry = lease.entry
        var dropStaleParts = false
        val burial = locked(SpoolLockSite.DETACH) {
            val idle = entry.leases.updateAndGet { it - lease }.isEmpty()
            lease.close()
            val discarding = ops[entry.key]?.let { it.kind == KeyOpKind.DISCARD && it.entry === entry } == true
            if (idle && entries[entry.key] === entry && !discarding) {
                dropStaleParts = leaveLocked(entry)
            } else {
                entry.update(SpoolState::detach)
            }
            entry.updateConnections()
            if (!lease.look) entry.lastUsed = clock()
            scheduleRetentionLocked()
            if (idle && entry in doomed) startBurialLocked(entry) else null
        }
        if (dropStaleParts) entry.deleteStaleParts()
        burial?.join()
    }

    private fun leaveLocked(entry: SpoolEntry): Boolean {
        val driver = entry.takeDriverLocked()?.also(Job::cancel)
        val state = entry.update(SpoolState::detach)
        driver?.let { entry.admission.releaseAbandoned() }
        if (resumable(state)) return driver != null && state.outcome == null
        val now = System.nanoTime()
        pauses.values.removeAll { until -> until - now <= 0 }
        state.pausedUntil?.takeIf { state.outcome == null && it - now > 0 }?.let { pauses[entry.key] = it }
        entries.remove(entry.key, entry)
        doomed += entry
        return false
    }

    private fun startPrepareLocked(
        lead: PendingAttach,
        replaced: SpoolEntry?,
        replacedDriver: Job?,
        waiters: MutableList<PendingAttach>,
    ): KeyOp {
        val request = lead.request
        val inherited = files.claimInherited(request.key)
        val doomedHere = doomedOf(request.key)
        val pausedUntil = pauses[request.key]
        return launchOpLocked(request.key, KeyOpKind.PREPARE, waiters, null, lead.look) { op ->
            var prepared: SpoolEntry? = null
            var failure: Throwable? = null
            try {
                if (replaced != null) retire(replaced, replacedDriver)
                prepared = newEntry(request, lead.seed, lead.transfer, inherited, doomedHere, pausedUntil)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (thrown: Throwable) {
                failure = thrown
            } finally {
                enterStateLock { finishPrepareLocked(request.key, op, prepared, failure) }
            }
        }
    }

    private fun finishPrepareLocked(key: String, op: KeyOp, prepared: SpoolEntry?, failure: Throwable?) {
        val live = liveWaitersLocked(op)
        val complete = prepared?.state?.value?.outcome == SpoolOutcome.Complete
        if (prepared != null && live.isNotEmpty() && (complete || !op.look && live.any { !it.look })) {
            entries[key] = prepared
            ops.remove(key, op)
            attachWaitersLocked(prepared, live)
            if (complete) scheduleRetentionLocked()
            notifyIfQuiescentLocked()
            return
        }
        if (prepared != null && complete) {
            if (!op.look) prepared.lastUsed = clock()
            entries[key] = prepared
        }
        ops.remove(key, op)
        val (looks, uses) = live.partition { it.look }
        looks.forEach { it.done.complete(Unit) }
        when {
            failure != null -> uses.forEach { it.done.completeExceptionally(failure) }
            prepared != null && uses.isNotEmpty() -> admitLocked(key, uses)
            else -> uses.forEach { it.done.cancel() }
        }
        pruneTransfersLocked()
        scheduleRetentionLocked()
        notifyIfQuiescentLocked()
    }

    private fun requestDiscardLocked(entry: SpoolEntry, transferId: Long, callerJob: Job?): KeyOp? {
        if (callerJob?.isActive == false) return null
        val busy = ops[entry.key]
        if (busy?.kind == KeyOpKind.DISCARD && busy.entry === entry && entry.state.value.transferId == transferId) return busy
        if (entries[entry.key] !== entry) return null
        return busy ?: startDiscardLocked(entry, transferId, ArrayList())
    }

    private fun startDiscardLocked(entry: SpoolEntry, transferId: Long, waiters: MutableList<PendingAttach>): KeyOp? {
        if (!entry.endAttempt(transferId)) return null
        val driver = entry.takeDriverLocked()
        return launchOpLocked(entry.key, KeyOpKind.DISCARD, waiters, entry) { op ->
            try {
                timed(SpoolLockSite.FENCE) { entry.retire() }
                files.markStale(entry.final)
                entry.loseUnpublished()
                stop(entry, driver)
                val leased = enterStateLock {
                    entries.remove(entry.key, entry)
                    entry.leases.value.isNotEmpty().also { leased -> if (leased) doomed += entry }
                }
                if (!leased) bury(entry)
            } finally {
                enterStateLock { finishNonPrepareOpLocked(entry.key, op, scheduleRetention = true) }
            }
        }
    }

    private fun startBurialLocked(entry: SpoolEntry): Job {
        lateinit var burial: Job
        burial = scope.launch(Dispatchers.IO, CoroutineStart.ATOMIC) {
            try {
                bury(entry)
            } finally {
                enterStateLock {
                    doomed -= entry
                    burials -= burial
                    scheduleRetentionLocked()
                    notifyIfQuiescentLocked()
                }
            }
        }
        burials += burial
        return burial
    }

    private fun startPurgeLocked(key: String, entry: SpoolEntry?, listed: List<File>? = null): KeyOp {
        files.claimInherited(key)
        val doomedHere = doomedOf(key)
        return launchOpLocked(key, KeyOpKind.PURGE, ArrayList(), entry) { op ->
            try {
                purge(key, entry, doomedHere, listed)
            } finally {
                enterStateLock { finishNonPrepareOpLocked(key, op, scheduleRetention = false) }
            }
        }
    }

    private fun finishNonPrepareOpLocked(key: String, op: KeyOp, scheduleRetention: Boolean) {
        val live = liveWaitersLocked(op)
        ops.remove(key, op)
        if (live.isEmpty()) pruneTransfersLocked() else admitLocked(key, live)
        if (scheduleRetention) scheduleRetentionLocked()
        notifyIfQuiescentLocked()
    }

    private fun liveWaitersLocked(op: KeyOp): List<PendingAttach> {
        val (live, dead) = op.waiters.partition { !it.left && it.callerJob?.isActive != false }
        dead.forEach { it.done.cancel() }
        return live
    }

    private fun launchOpLocked(
        key: String,
        kind: KeyOpKind,
        waiters: MutableList<PendingAttach>,
        entry: SpoolEntry?,
        look: Boolean = false,
        run: suspend (KeyOp) -> Unit,
    ): KeyOp {
        val op = KeyOp(kind, waiters, entry, look)
        ops[key] = op
        op.job = scope.launch(Dispatchers.IO, CoroutineStart.ATOMIC) { run(op) }
        return op
    }

    private fun settle() {
        pendingSettles.incrementAndGet()
        scope.launch(Dispatchers.IO, CoroutineStart.ATOMIC) {
            var decremented = false
            try {
                enterStateLock {
                    pendingSettles.decrementAndGet()
                    decremented = true
                    scheduleRetentionLocked()
                }
            } finally {
                if (!decremented) {
                    pendingSettles.decrementAndGet()
                    enterStateLock { notifyIfQuiescentLocked() }
                }
            }
        }
    }

    private fun scheduleRetentionLocked() {
        retentionNeeded = true
        if (retentionRunning) return
        retentionRunning = true
        scope.launch(Dispatchers.IO, CoroutineStart.ATOMIC) { runRetention() }
    }

    private fun runRetention() {
        var done = false
        try {
            while (!done) {
                locked(SpoolLockSite.RETAIN) {
                    retentionNeeded = false
                    evictionsLocked()
                }
                done = enterStateLock {
                    if (retentionNeeded) {
                        false
                    } else {
                        retentionRunning = false
                        notifyIfQuiescentLocked()
                        true
                    }
                }
            }
        } finally {
            if (!done) {
                enterStateLock {
                    retentionRunning = false
                    notifyIfQuiescentLocked()
                }
            }
        }
    }

    private fun evictionsLocked() {
        val byKey = files.onDisk(::doomedOwnsLocked).groupBy(files::keyOf)
        val decided = entries.filterKeys { it !in ops }
        val failed = decided.filterValues { it.state.value.outcome.failed() && it.leases.value.isEmpty() }.keys
        val tracked = (decided - failed).map { (key, entry) -> SpoolUsage(key, entry.state.value, key in currentKeys, entry.lastUsed) }
        val untracked = (byKey - entries.keys - ops.keys).map { (key, group) ->
            SpoolUsage(key, group.sumOf(File::length), retained = key in currentKeys, lastUsed = group.maxOf(File::lastModified))
        }
        val chosen = failed + spoolEvictions(tracked + untracked, budget.maxBytes, budget.maxFiles)
        chosen.forEach { key -> startPurgeLocked(key, entries.remove(key)) }
        pruneTransfersLocked()
    }

    private fun pruneTransfersLocked() {
        synchronized(transfers) {
            transfers.entries.removeAll { (key, transfer) -> key !in entries && key !in ops && !transfer.joined }
        }
    }

    private fun newEntry(
        request: SpoolRequest,
        seed: (File) -> Boolean,
        transfer: AdmissionTransfer,
        inherited: File?,
        doomedHere: List<SpoolEntry>,
        pausedUntil: Long?,
    ): SpoolEntry {
        val generation = generations.incrementAndGet()
        val (final, length) = files.prepare(request.key, generation, inherited, doomedHere) { seeded ->
            timed(SpoolLockSite.SEED) { runCatching { seed(seeded) }.getOrDefault(false) }
        }
        val complete = length?.let { SpoolState.complete(it, policy) }
        val initial = complete ?: SpoolState.start(policy, pausedUntil?.takeIf { it - System.nanoTime() > 0 })
        val entry = SpoolEntry(request.key, request, directory, initial, transfer, generation, budget.maxConnections, stateLock, final, accepts)
        if (complete != null) {
            entry.lastUsed = final.lastModified()
            entry.publish(initial.transferId)
        }
        return entry
    }

    private fun stale(entry: SpoolEntry): Boolean =
        entry.leases.value.isEmpty() && entry.finalFile.value?.let { !files.fresh(it) } == true

    private fun resumable(state: SpoolState): Boolean =
        state.outcome == SpoolOutcome.Complete || state.outcome == null && state.head?.validator != null

    private suspend fun stop(entry: SpoolEntry, driver: Job?) {
        if (driver == null) return
        driver.cancel()
        val drained = timed(SpoolLockSite.DRAIN) { withTimeoutOrNull(drainMs) { driver.join() } != null }
        if (!drained) entry.admission.releaseAbandoned()
    }

    private suspend fun retire(entry: SpoolEntry, driver: Job?) {
        timed(SpoolLockSite.FENCE) { entry.retire() }
        stop(entry, driver)
    }

    private fun purge(key: String, entry: SpoolEntry?, doomedHere: List<SpoolEntry>, listed: List<File>?) {
        entry?.let { timed(SpoolLockSite.FENCE) { it.retire() } }
        (listed ?: files.ofKey(key) { file -> doomedHere.any { it.owns(file) } }).forEach(File::delete)
    }

    private fun bury(entry: SpoolEntry) {
        timed(SpoolLockSite.FENCE) { entry.retire() }
        timed(SpoolLockSite.DROP) { files.deleteOwned(entry) }
    }

    private fun doomedOf(key: String): List<SpoolEntry> = doomed.filter { it.key == key }

    private fun doomedOwnsLocked(file: File): Boolean = doomed.any { it.owns(file) }

    private fun SpoolEntry.takeDriverLocked(): Job? = transfer.also { transfer = null }

    private fun isQuiescentLocked(): Boolean =
        pendingSettles.get() == 0 && ops.isEmpty() && !retentionRunning && !retentionNeeded && activeClears.isEmpty() && burials.isEmpty()

    private fun notifyIfQuiescentLocked() {
        if (isQuiescentLocked()) {
            idleSignal?.complete(Unit)
            idleSignal = null
        }
    }

    private inline fun <T> locked(site: SpoolLockSite, block: () -> T): T {
        val asked = System.nanoTime()
        return enterStateLock {
            val held = System.nanoTime()
            try {
                block()
            } finally {
                observer.locked(site, held - asked, System.nanoTime() - held)
            }
        }
    }

    private inline fun <T> enterStateLock(block: () -> T): T {
        check(entryMonitorDepth.get() == 0) { "MediaSpool.stateLock acquired while holding a SpoolEntry monitor" }
        return synchronized(stateLock, block)
    }

    private inline fun <T> timed(site: SpoolLockSite, block: () -> T): T {
        val started = System.nanoTime()
        try {
            return block()
        } finally {
            observer.locked(site, 0, System.nanoTime() - started)
        }
    }

}

private enum class KeyOpKind { PREPARE, PURGE, DISCARD }

private class PendingAttach(
    val request: SpoolRequest,
    val transfer: AdmissionTransfer,
    val consumer: AdmissionConsumer,
    val seed: (File) -> Boolean,
    val hold: suspend () -> Unit,
    val reservation: AdmissionReservation?,
    val attached: AtomicReference<SpoolLease?>,
    val callerJob: Job?,
    val look: Boolean,
    val done: CompletableDeferred<Unit> = CompletableDeferred(),
    var left: Boolean = false,
)

private class KeyOp(
    val kind: KeyOpKind,
    val waiters: MutableList<PendingAttach>,
    val entry: SpoolEntry?,
    val look: Boolean,
) {
    lateinit var job: Job
}

internal class SpoolAudit(
    val entries: Map<String, SpoolEntry>,
    val ops: Map<String, String>,
    val opEntries: Map<String, SpoolEntry?>,
    val waiters: Map<String, Int>,
    val doomed: Int,
    val retentionIdle: Boolean,
    val activeClears: Int,
    val roles: Map<String, AdmissionRole?>,
)

internal enum class SpoolLockSite { ATTACH, DETACH, DISCARD, RETAIN, CURRENT, CLEAR, KEY, SEED, DRAIN, FENCE, DROP, AUDIT, KNOWN }

internal fun interface SpoolLockObserver {
    fun locked(site: SpoolLockSite, waitNanos: Long, holdNanos: Long)

    companion object {
        val None = SpoolLockObserver { _, _, _ -> }
    }
}

private fun SpoolOutcome?.failed(): Boolean = this == SpoolOutcome.Failed || this == SpoolOutcome.TooLarge

private const val SPOOL_STALL_MS = 5_000L
private const val HTTP_UNAVAILABLE = 503
private const val RETRY_AFTER = "Retry-After"
private const val SPOOL_DRAIN_MS = 250L
private const val CLEAR_DECISIONS = 2
