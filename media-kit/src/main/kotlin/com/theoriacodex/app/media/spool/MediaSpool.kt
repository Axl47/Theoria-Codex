package com.theoriacodex.app.media.spool

import com.theoriacodex.app.diagnostics.NetworkUsage
import com.theoriacodex.app.media.MediaHttpException
import com.theoriacodex.app.media.admission.AdmissionConsumer
import com.theoriacodex.app.media.admission.AdmissionReservation
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.AdmissionTransfer
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.media.validateOfflineMediaFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient

private val entryMonitorDepth = ThreadLocal.withInitial { 0 }

internal class SpoolRequest(
    val url: String,
    val headers: Map<String, String>,
    val usage: NetworkUsage.Stack = NetworkUsage.Stack.DOWNLOAD,
) {
    val key: String = MessageDigest.getInstance("SHA-256")
        .digest((listOf(url) + headers.toSortedMap().map { (name, value) -> "$name: $value" }).joinToString("\n").toByteArray())
        .toHexString()
}

internal data class SpoolBudget(
    val maxBytes: Long = 128L * 1024 * 1024,
    val maxFiles: Int = 64,
    val maxAgeMs: Long = 24 * 60 * 60_000L,
    val maxConnections: Int = 4,
)

internal enum class SpoolOrigin { STARTED, JOINED, COMPLETE }

internal class SpoolLease internal constructor(
    internal val entry: SpoolEntry,
    private val consumer: AdmissionConsumer,
    internal val hold: suspend () -> Unit,
    val origin: SpoolOrigin,
) {
    var role: AdmissionRole
        get() = consumer.role
        set(value) {
            consumer.role = value
            entry.updateConnections()
        }

    val view: SpoolView get() = entry.state.value.view

    val views: Flow<SpoolView> get() = entry.state.map { it.view }.distinctUntilChanged()

    fun read(view: SpoolView, position: Long, buffer: ByteArray, offset: Int = 0, length: Int = buffer.size - offset): Int {
        require(position >= 0 && offset >= 0 && length >= 0 && offset + length <= buffer.size)
        if (entry.state.value.transferId != view.transferId) throw SpoolRestartedException()
        val count = minOf(length.toLong(), view.contiguousPrefix - position).toInt()
        if (count <= 0) return if (position >= (view.totalLength ?: Long.MAX_VALUE)) -1 else 0
        return entry.openForRead(view.transferId).use { file ->
            file.seek(position)
            file.read(buffer, offset, count)
        }
    }

    internal fun close() = consumer.close()

    suspend fun awaitComplete(): File {
        val (state, file) = combine(entry.state, entry.finalFile, ::Pair)
            .first { (state, file) -> state.outcome != null && (state.outcome != SpoolOutcome.Complete || file != null) }
        return when (state.outcome) {
            SpoolOutcome.Complete -> checkNotNull(file)
            SpoolOutcome.TooLarge -> throw SpoolFailure.TooLarge(state.policy.maxBytes)
            else -> throw state.failure ?: SpoolFailure.Transport(IOException("The media download failed"))
        }
    }
}

internal class SpoolRestartedException : IOException("The file changed while it was read; start again from its new transfer")

internal sealed class SpoolFailure(message: String, cause: Throwable? = null) : IOException(message, cause) {
    class Http(val code: Int) : SpoolFailure("The media host answered HTTP $code")

    class TooLarge(val maxBytes: Long) : SpoolFailure("Media exceeds its $maxBytes-byte limit")

    class Transport(cause: IOException) : SpoolFailure(cause.message ?: "The media download failed", cause)

    companion object {
        fun of(failure: IOException): SpoolFailure = when (failure) {
            is SpoolFailure -> failure
            is MediaHttpException -> if (failure.code >= HTTP_CLIENT_ERROR) Http(failure.code) else Transport(failure)
            else -> Transport(failure)
        }
    }
}

internal class SpoolEntry(
    val key: String,
    val request: SpoolRequest,
    private val directory: File,
    initial: SpoolState,
    val admission: AdmissionTransfer,
    generation: Long,
    private val maxConnections: Int,
    private val stateLock: Any = Any(),
) {
    val state = MutableStateFlow(initial)
    val connections = MutableStateFlow(1)
    val onScreen = MutableStateFlow(false)
    val finalFile = MutableStateFlow<File?>(null)
    val leases = MutableStateFlow(emptyList<SpoolLease>())
    @Volatile
    var transfer: Job? = null
    var lastUsed = 0L

    @Volatile
    private var finishedTransfer: Long? = null
    private var retired = false
    val final: File get() = File(directory, key)

    val partPrefix = "$key.$generation."

    fun part(transferId: Long): File = File(directory, "$partPrefix$transferId$PART_SUFFIX")

    fun updateConnections() = synchronized(connections) {
        val roles = leases.value.map(SpoolLease::role)
        connections.value = if (AdmissionRole.ACTIVE in roles) maxConnections else 1
        onScreen.value = roles.any(AdmissionRole::onScreen)
    }

    suspend fun <T> withTurn(step: suspend () -> T): T {
        while (true) {
            if (held()) {
                admission.cancelReservation()
                awaitHolds()
            }
            val granted = admission.withTurn { if (held()) null else Granted(step()) }
            if (granted != null) return granted.value
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun awaitHolds() {
        combine(leases, onScreen, ::Pair).mapLatest { (current, visible) -> if (!visible) current.forEach { it.hold() } }.first()
    }

    private suspend fun held(): Boolean = !onScreen.value && coroutineScope {
        leases.value.any { lease ->
            val probe = launch(start = CoroutineStart.UNDISPATCHED) { lease.hold() }
            probe.isActive.also { probe.cancel() }
        }
    }

    private class Granted<T>(val value: T)

    inline fun <R> step(change: (SpoolState) -> Pair<SpoolState, R>): Pair<SpoolState, R> {
        while (true) {
            val old = state.value
            val (next, result) = change(old)
            if (state.compareAndSet(old, next)) return next to result
        }
    }

    inline fun update(change: (SpoolState) -> SpoolState): SpoolState = step { change(it) to Unit }.first

    fun publish(transferId: Long) {
        finishedTransfer = transferId
        finalFile.value = final
    }

    fun <T> ifGranted(transferId: Long, claimId: Long, block: () -> T): T? = withMonitor {
        val granted = state.value.claims.any { it.id == claimId && it.reserved > it.committed }
        if (retired || state.value.transferId != transferId || !granted) null else block()
    }

    fun retire() = withMonitor { retired = true }

    fun deleteStaleParts() = withMonitor {
        val current = part(state.value.transferId)
        directory.listFiles().orEmpty().filter { it.name.startsWith(partPrefix) && it != current }.forEach(File::delete)
    }

    fun finish(state: SpoolState) {
        withMonitor {
            if (retired || finalFile.value != null) return
            val part = part(state.transferId)
            try {
                if (part.length() != state.totalLength) throw IOException("The finished download is missing bytes")
                validateOfflineMediaFile(part)
                if (!part.renameTo(final)) throw IOException("The finished download could not be kept")
                publish(state.transferId)
                deleteStaleParts()
            } catch (failed: IOException) {
                update { it.lost(SpoolFailure.Transport(failed)) }
            }
        }
    }

    fun openForRead(transferId: Long): RandomAccessFile {
        val file = withMonitor {
            try {
                RandomAccessFile(published(transferId) ?: part(transferId), "r")
            } catch (missing: FileNotFoundException) {
                throw if (state.value.transferId != transferId) SpoolRestartedException() else missing
            }
        }
        if (state.value.transferId != transferId) {
            file.close()
            throw SpoolRestartedException()
        }
        return file
    }

    internal fun <T> withMonitorForTest(block: () -> T): T = withMonitor(block)

    private inline fun <T> withMonitor(block: () -> T): T {
        check(!Thread.holdsLock(stateLock)) { "SpoolEntry monitor acquired while holding MediaSpool.stateLock" }
        synchronized(this) {
            val depth = entryMonitorDepth.get()
            entryMonitorDepth.set(depth + 1)
            try {
                return block()
            } finally {
                entryMonitorDepth.set(depth)
            }
        }
    }

    private fun published(transferId: Long): File? = finalFile.value?.takeIf { finishedTransfer == transferId }
}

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
) {
    private val client = client.newBuilder().readTimeout(stallMs, TimeUnit.MILLISECONDS).build()
    private val stateLock = Any()
    private val entries = mutableMapOf<String, SpoolEntry>()
    private val ops = mutableMapOf<String, KeyOp>()
    private var currentKeys = emptySet<String>()
    private val currentSeq = AtomicLong()
    private var appliedCurrentSeq = 0L
    private val generations = AtomicLong()
    private val transfers = mutableMapOf<String, AdmissionTransfer>()
    private val pendingSettles = AtomicInteger()
    private var retentionNeeded = false
    private var retentionRunning = false
    private val activeClears = mutableSetOf<Job>()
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
        val (transfer, consumer) = synchronized(transfers) {
            transfers.getOrPut(request.key, admission::transfer).let { transfer -> transfer to transfer.join(role.value) }
        }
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
            withContext(io + NonCancellable) {
                val lease = attached.get()
                if (lease != null) detach(lease) else enterStateLock { pruneTransfersLocked() }
            }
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

    suspend fun clear() {
        currentCoroutineContext().ensureActive()
        val callerJob = currentCoroutineContext()[Job]
        val job = withContext(io) { startClear(callerJob) }
        currentCoroutineContext().ensureActive()
        job?.join()
    }

    internal fun busyKeys(): Set<String> = enterStateLock { ops.keys.toSet() }

    internal fun pendingWaiters(key: String): Int = enterStateLock { ops[key]?.waiters?.size ?: 0 }

    internal fun isRetentionIdle(): Boolean = enterStateLock { pendingSettles.get() == 0 && !retentionRunning && !retentionNeeded }

    internal fun trackedNow(): Map<String, SpoolEntry> = enterStateLock { entries.toMap() }

    internal suspend fun tracked(): Map<String, SpoolEntry> = withContext(io) {
        locked(SpoolLockSite.AUDIT) { entries.toMap() }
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

    suspend fun byteCount(): Long = withContext(Dispatchers.IO) {
        (1..BYTE_COUNT_LISTINGS).firstNotNullOfOrNull { listedBytes() } ?: directory.listFiles().orEmpty().sumOf(File::length)
    }

    private fun listedBytes(): Long? {
        val files = directory.listFiles().orEmpty().filter(File::isFile)
        val bytes = files.sumOf(File::length)
        return bytes.takeIf { files.all(File::exists) }
    }

    private suspend fun attach(
        request: SpoolRequest,
        transfer: AdmissionTransfer,
        consumer: AdmissionConsumer,
        seed: (File) -> Boolean,
        hold: suspend () -> Unit,
        reservation: AdmissionReservation?,
        attached: AtomicReference<SpoolLease?>,
    ) = withContext(io) {
        currentCoroutineContext().ensureActive()
        val callerJob = currentCoroutineContext()[Job]
        val asked = System.nanoTime()
        val pending = locked(SpoolLockSite.ATTACH) {
            enqueueOrAttachLocked(request, transfer, consumer, seed, hold, reservation, attached, callerJob)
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

    private fun enqueueOrAttachLocked(
        request: SpoolRequest,
        transfer: AdmissionTransfer,
        consumer: AdmissionConsumer,
        seed: (File) -> Boolean,
        hold: suspend () -> Unit,
        reservation: AdmissionReservation?,
        attached: AtomicReference<SpoolLease?>,
        callerJob: Job?,
    ): PendingAttach? {
        if (callerJob?.isActive == false) return null
        val waiter = PendingAttach(request, transfer, consumer, seed, hold, reservation, attached, callerJob)
        val activeOp = ops[request.key]
        if (activeOp != null) {
            activeOp.waiters += waiter
            return waiter
        }
        return if (admitLocked(request.key, listOf(waiter))) null else waiter
    }

    private fun admitLocked(key: String, waiters: List<PendingAttach>): Boolean {
        val current = entries[key]
        if (current != null && !current.state.value.outcome.failed() && !stale(current)) {
            attachWaitersLocked(current, waiters)
            return true
        }
        val replaced = current?.also { entries.remove(key, it) }
        val replacedDriver = replaced?.takeDriverLocked()
        val first = waiters.first()
        startPrepareLocked(first.request, first.transfer, first.seed, replaced, replacedDriver, waiters.toMutableList())
        return false
    }

    private fun attachWaitersLocked(entry: SpoolEntry, waiters: List<PendingAttach>) {
        waiters.forEach { waiter ->
            registerLocked(entry, waiter.consumer, waiter.hold, waiter.reservation, waiter.attached)
            waiter.done.complete(Unit)
        }
    }

    private fun startClear(callerJob: Job?): Job? = locked(SpoolLockSite.CLEAR) {
        if (callerJob?.isActive == false) return@locked null
        val files = filesOnDisk().groupBy(::keyOf)
        val known = entries.keys + files.keys + ops.keys
        val purges = ArrayList<Job>()
        val busy = ArrayList<Pair<String, KeyOp>>()
        known.forEach { key ->
            val existingOp = ops[key]
            if (existingOp != null) {
                busy += key to existingOp
            } else if (entries[key]?.state?.value?.held != true) {
                purges += startPurgeLocked(key, entries.remove(key)).job
            }
        }
        if (purges.isEmpty() && busy.isEmpty()) return@locked null
        lateinit var clearJob: Job
        clearJob = scope.launch(Dispatchers.IO, CoroutineStart.ATOMIC) {
            try {
                awaitClearBusy(busy)
                purges.joinAll()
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
                val purgeJob = locked(SpoolLockSite.CLEAR) {
                    val currentOp = ops[key]
                    when {
                        currentOp != null -> currentOp.job.takeIf { currentOp.kind == KeyOpKind.PURGE }
                        entries[key]?.state?.value?.held == true -> null
                        else -> startPurgeLocked(key, entries.remove(key)).job
                    }
                }
                purgeJob?.join()
            }
        }
    }

    private fun registerLocked(
        entry: SpoolEntry,
        consumer: AdmissionConsumer,
        hold: suspend () -> Unit,
        reservation: AdmissionReservation?,
        attached: AtomicReference<SpoolLease?>,
    ) {
        val starts = entry.state.value.outcome == null && entry.transfer?.isActive != true
        val origin = when {
            entry.state.value.outcome == SpoolOutcome.Complete -> SpoolOrigin.COMPLETE
            starts -> SpoolOrigin.STARTED
            else -> SpoolOrigin.JOINED
        }
        val lease = SpoolLease(entry, consumer, hold, origin)
        entry.update(SpoolState::attach)
        entry.leases.update { it + lease }
        attached.set(lease)
        entry.lastUsed = clock()
        entry.updateConnections()
        if (starts) {
            entry.transfer = scope.launch { SpoolTransfer(entry, client, reservation, stallMs, ::settle).run() }
        }
    }

    private suspend fun detach(lease: SpoolLease) {
        val entry = lease.entry
        val drainOp = locked(SpoolLockSite.DETACH) {
            val idle = entry.leases.updateAndGet { it - lease }.isEmpty()
            lease.close()
            entry.update(SpoolState::detach)
            entry.updateConnections()
            entry.lastUsed = clock()
            when {
                !idle -> null
                entries[entry.key] !== entry -> {
                    scheduleRetentionLocked()
                    null
                }
                entry.transfer == null && entry.state.value.outcome == SpoolOutcome.Complete -> {
                    scheduleRetentionLocked()
                    null
                }
                else -> startDrainLocked(entry, entry.takeDriverLocked())
            }
        }
        drainOp?.job?.join()
    }

    private fun startPrepareLocked(
        request: SpoolRequest,
        transfer: AdmissionTransfer,
        seed: (File) -> Boolean,
        replaced: SpoolEntry?,
        replacedDriver: Job?,
        waiters: MutableList<PendingAttach>,
    ): KeyOp = launchOpLocked(request.key, KeyOpKind.PREPARE, waiters) { op ->
        var prepared: SpoolEntry? = null
        var failure: Throwable? = null
        try {
            if (replaced != null) retire(replaced, replacedDriver)
            prepared = newEntry(request, seed, transfer)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (thrown: Throwable) {
            failure = thrown
        } finally {
            enterStateLock { finishPrepareLocked(request.key, op, prepared, failure) }
        }
    }

    private fun finishPrepareLocked(key: String, op: KeyOp, prepared: SpoolEntry?, failure: Throwable?) {
        val live = liveWaitersLocked(op)
        if (prepared != null && live.isNotEmpty()) {
            entries[key] = prepared
            ops.remove(key, op)
            attachWaitersLocked(prepared, live)
            scheduleRetentionLocked()
            notifyIfQuiescentLocked()
            return
        }
        if (prepared != null && prepared.state.value.outcome == SpoolOutcome.Complete) {
            prepared.lastUsed = clock()
            entries[key] = prepared
        }
        ops.remove(key, op)
        if (failure != null) live.forEach { it.done.completeExceptionally(failure) } else live.forEach { it.done.cancel() }
        pruneTransfersLocked()
        scheduleRetentionLocked()
        notifyIfQuiescentLocked()
    }

    private fun startDrainLocked(entry: SpoolEntry, driver: Job?): KeyOp =
        launchOpLocked(entry.key, KeyOpKind.DRAIN, ArrayList()) { op ->
            try {
                keepOrDrop(entry, driver)
            } finally {
                enterStateLock { finishNonPrepareOpLocked(entry.key, op, scheduleRetention = true) }
            }
        }

    private fun startPurgeLocked(key: String, entry: SpoolEntry?): KeyOp =
        launchOpLocked(key, KeyOpKind.PURGE, ArrayList()) { op ->
            try {
                purge(key, entry)
            } finally {
                enterStateLock { finishNonPrepareOpLocked(key, op, scheduleRetention = false) }
            }
        }

    private fun finishNonPrepareOpLocked(key: String, op: KeyOp, scheduleRetention: Boolean) {
        val live = liveWaitersLocked(op)
        if (live.isEmpty()) {
            ops.remove(key, op)
            pruneTransfersLocked()
            if (scheduleRetention) scheduleRetentionLocked()
            notifyIfQuiescentLocked()
            return
        }
        ops.remove(key, op)
        if (admitLocked(key, live)) {
            if (scheduleRetention) scheduleRetentionLocked()
            notifyIfQuiescentLocked()
        }
    }

    private fun liveWaitersLocked(op: KeyOp): List<PendingAttach> {
        val (live, dead) = op.waiters.partition { !it.left && it.callerJob?.isActive != false }
        dead.forEach { it.done.cancel() }
        return live
    }

    private fun launchOpLocked(key: String, kind: KeyOpKind, waiters: MutableList<PendingAttach>, run: suspend (KeyOp) -> Unit): KeyOp {
        val op = KeyOp(kind, waiters)
        ops[key] = op
        op.job = scope.launch(Dispatchers.IO, CoroutineStart.ATOMIC) { run(op) }
        return op
    }

    private suspend fun keepOrDrop(entry: SpoolEntry, driver: Job?) {
        if (stop(entry, driver) && resumable(entry.state.value)) {
            entry.deleteStaleParts()
        } else if (locked(SpoolLockSite.DETACH) { entries.remove(entry.key, entry) }) {
            drop(entry)
        }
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
        val files = filesOnDisk().groupBy(::keyOf)
        val decided = entries.filterKeys { it !in ops }
        val failed = decided.filterValues { it.state.value.outcome.failed() && it.leases.value.isEmpty() }.keys
        val tracked = (decided - failed).map { (key, entry) -> SpoolUsage(key, entry.state.value, key in currentKeys, entry.lastUsed) }
        val untracked = (files - entries.keys - ops.keys).map { (key, group) ->
            SpoolUsage(key, group.sumOf(File::length), retained = key in currentKeys, lastUsed = group.maxOf(File::lastModified))
        }
        val chosen = failed + spoolEvictions(tracked + untracked, budget.maxBytes, budget.maxFiles)
        chosen.forEach { key -> startPurgeLocked(key, entries.remove(key)) }
        pruneTransfersLocked()
    }

    private fun pruneTransfersLocked() {
        synchronized(transfers) {
            transfers.entries.removeAll { (key, transfer) -> key !in entries && key !in ops && transfer.role == null }
        }
    }

    private fun newEntry(request: SpoolRequest, seed: (File) -> Boolean, transfer: AdmissionTransfer): SpoolEntry {
        directory.mkdirs()
        val final = File(directory, request.key)
        keyFiles(request.key) { it == final }.forEach(File::delete)
        if (final.exists() && !fresh(final)) final.delete()
        if (!final.exists()) {
            val seeded = File(directory, "${request.key}$SEED_SUFFIX")
            val copied = timed(SpoolLockSite.SEED) { runCatching { seed(seeded) }.getOrDefault(false) }
            if (copied && fresh(seeded) && media(seeded)) seeded.renameTo(final)
            seeded.delete()
        }
        val complete = final.takeIf(File::isFile)?.let { SpoolState.complete(it.length(), policy) }
        val initial = complete ?: SpoolState.start(policy)
        return SpoolEntry(request.key, request, directory, initial, transfer, generations.incrementAndGet(), budget.maxConnections, stateLock).also { entry ->
            if (complete != null) entry.publish(initial.transferId)
        }
    }

    private fun stale(entry: SpoolEntry): Boolean =
        entry.state.value.outcome == SpoolOutcome.Complete && entry.leases.value.isEmpty() && !fresh(entry.final)

    private fun resumable(state: SpoolState): Boolean =
        state.outcome == SpoolOutcome.Complete || state.outcome == null && state.head?.validator != null

    private suspend fun stop(entry: SpoolEntry, driver: Job?): Boolean {
        if (driver == null) return true
        driver.cancel()
        val drained = timed(SpoolLockSite.DRAIN) { withTimeoutOrNull(drainMs) { driver.join() } != null }
        if (!drained) entry.admission.releaseAbandoned()
        return drained
    }

    private suspend fun retire(entry: SpoolEntry, driver: Job?) {
        timed(SpoolLockSite.FENCE) { entry.retire() }
        stop(entry, driver)
    }

    private fun drop(entry: SpoolEntry) {
        timed(SpoolLockSite.FENCE) { entry.retire() }
        directory.listFiles().orEmpty().filter { it.name.startsWith(entry.partPrefix) }.forEach(File::delete)
    }

    private fun purge(key: String, entry: SpoolEntry?) {
        entry?.let { timed(SpoolLockSite.FENCE) { it.retire() } }
        keyFiles(key).forEach(File::delete)
    }

    private fun filesOnDisk(excluded: (File) -> Boolean = { false }): List<File> =
        directory.listFiles().orEmpty().filter { it.isFile && !excluded(it) }

    private fun keyFiles(key: String, excluded: (File) -> Boolean = { false }): List<File> =
        directory.listFiles().orEmpty().filter { keyOf(it) == key && !excluded(it) }

    private fun SpoolEntry.takeDriverLocked(): Job? = transfer.also { transfer = null }

    private fun isQuiescentLocked(): Boolean =
        pendingSettles.get() == 0 && ops.isEmpty() && !retentionRunning && !retentionNeeded && activeClears.isEmpty()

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

    private fun fresh(file: File): Boolean =
        file.isFile && file.length() in 1..policy.maxBytes && clock() - file.lastModified() <= budget.maxAgeMs

    private fun media(file: File): Boolean = runCatching { validateOfflineMediaFile(file) }.isSuccess

    private fun keyOf(file: File): String = file.name.substringBefore('.')

    private enum class KeyOpKind { PREPARE, DRAIN, PURGE }

    private class PendingAttach(
        val request: SpoolRequest,
        val transfer: AdmissionTransfer,
        val consumer: AdmissionConsumer,
        val seed: (File) -> Boolean,
        val hold: suspend () -> Unit,
        val reservation: AdmissionReservation?,
        val attached: AtomicReference<SpoolLease?>,
        val callerJob: Job?,
        val done: CompletableDeferred<Unit> = CompletableDeferred(),
        var left: Boolean = false,
    )

    private class KeyOp(
        val kind: KeyOpKind,
        val waiters: MutableList<PendingAttach>,
    ) {
        lateinit var job: Job
    }
}

internal enum class SpoolLockSite { ATTACH, DETACH, RETAIN, CURRENT, CLEAR, KEY, SEED, DRAIN, FENCE, AUDIT }

internal fun interface SpoolLockObserver {
    fun locked(site: SpoolLockSite, waitNanos: Long, holdNanos: Long)

    companion object {
        val None = SpoolLockObserver { _, _, _ -> }
    }
}

private fun SpoolOutcome?.failed(): Boolean = this == SpoolOutcome.Failed || this == SpoolOutcome.TooLarge

private const val PART_SUFFIX = ".part"
private const val SEED_SUFFIX = ".seed"
private const val HTTP_CLIENT_ERROR = 400
private const val SPOOL_STALL_MS = 5_000L
private const val SPOOL_DRAIN_MS = 250L
private const val BYTE_COUNT_LISTINGS = 3
