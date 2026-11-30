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
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient

internal class SpoolRequest(
    val url: String,
    val headers: Map<String, String>,
    val usage: NetworkUsage.Stack = NetworkUsage.Stack.DOWNLOAD,
    unkeyedHeaders: Set<String> = emptySet(),
) {
    val key: String = MessageDigest.getInstance("SHA-256")
        .digest(
            (listOf(url) + headers.filterKeys { name -> unkeyedHeaders.none { it.equals(name, ignoreCase = true) } }
                .toSortedMap().map { (name, value) -> "$name: $value" }).joinToString("\n").toByteArray(),
        )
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
    private val accepts: (File) -> Unit = ::validateOfflineMediaFile,
) {
    val state = MutableStateFlow(initial)
    val connections = MutableStateFlow(1)
    val onScreen = MutableStateFlow(false)
    val finalFile = MutableStateFlow<File?>(null)
    val leases = MutableStateFlow(emptyList<SpoolLease>())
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

    fun <T> ifGranted(transferId: Long, claimId: Long, block: () -> T): T? = synchronized(this) {
        val granted = state.value.claims.any { it.id == claimId && it.reserved > it.committed }
        if (retired || state.value.transferId != transferId || !granted) null else block()
    }

    fun retire() = synchronized(this) { retired = true }

    fun deleteStaleParts() = synchronized(this) {
        val current = part(state.value.transferId)
        directory.listFiles().orEmpty().filter { it.name.startsWith(partPrefix) && it != current }.forEach(File::delete)
    }

    fun finish(state: SpoolState) {
        synchronized(this) {
            if (retired || finalFile.value != null) return
            val part = part(state.transferId)
            try {
                if (part.length() != state.totalLength) throw IOException("The finished download is missing bytes")
                accepts(part)
                if (!part.renameTo(final)) throw IOException("The finished download could not be kept")
                publish(state.transferId)
                deleteStaleParts()
            } catch (failed: IOException) {
                update { it.lost(SpoolFailure.Transport(failed)) }
            }
        }
    }

    fun openForRead(transferId: Long): RandomAccessFile {
        val file = synchronized(this) {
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

    private fun published(transferId: Long): File? = finalFile.value?.takeIf { finishedTransfer == transferId }
}

internal class MediaSpool(
    private val directory: File,
    client: OkHttpClient,
    private val policy: SpoolPolicy = SpoolPolicy(),
    private val budget: SpoolBudget = SpoolBudget(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val stallMs: Long = SPOOL_STALL_MS,
    private val admission: MediaAdmission = MediaAdmission.shared,
    private val drainMs: Long = SPOOL_DRAIN_MS,
    private val accepts: (File) -> Unit = ::validateOfflineMediaFile,
) {
    private val client = client.newBuilder().readTimeout(stallMs, TimeUnit.MILLISECONDS).build()
    private val mutex = Mutex()
    private val entries = mutableMapOf<String, SpoolEntry>()
    private var currentKeys = emptySet<String>()
    private var generations = 0L
    private val transfers = mutableMapOf<String, AdmissionTransfer>()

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
            attached.get()?.let { lease -> withContext(NonCancellable) { detach(lease) } }
        }
    }

    suspend fun markCurrent(keys: Collection<String>) = mutex.withLock { currentKeys = keys.toSet() }

    suspend fun completedFile(key: String): File? = withContext(Dispatchers.IO) {
        mutex.withLock {
            (entries[key]?.finalFile?.value ?: File(directory, key)).takeIf(::fresh)
        }
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val held = entries.filterValues { it.state.value.held }.keys
            entries.filterKeys { it !in held }.values.forEach(SpoolEntry::retire)
            entries.keys.retainAll(held)
            directory.listFiles().orEmpty().filterNot { keyOf(it) in held }.forEach(File::delete)
        }
    }

    suspend fun byteCount(): Long = withContext(Dispatchers.IO) {
        mutex.withLock { directory.listFiles().orEmpty().filter(File::isFile).sumOf(File::length) }
    }

    private suspend fun attach(
        request: SpoolRequest,
        transfer: AdmissionTransfer,
        consumer: AdmissionConsumer,
        seed: (File) -> Boolean,
        hold: suspend () -> Unit,
        reservation: AdmissionReservation?,
        attached: AtomicReference<SpoolLease?>,
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val existing = entries[request.key]?.takeUnless { it.state.value.outcome.failed() || stale(it) }
            if (existing == null) entries[request.key]?.let { replaced -> retire(replaced) }
            val entry = existing ?: newEntry(request, seed, transfer).also { entries[request.key] = it }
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
                entry.transfer = scope.launch { SpoolTransfer(entry, client, reservation, stallMs) { settle(entry) }.run() }
            }
        }
    }

    private suspend fun detach(lease: SpoolLease) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val entry = lease.entry
            val idle = entry.leases.updateAndGet { it - lease }.isEmpty()
            lease.close()
            entry.update(SpoolState::detach)
            entry.updateConnections()
            entry.lastUsed = clock()
            if (idle) keepOrDrop(entry)
            evict()
        }
    }

    private suspend fun keepOrDrop(entry: SpoolEntry) {
        if (stop(entry) && resumable(entry.state.value)) {
            entry.deleteStaleParts()
        } else if (entries[entry.key] === entry) {
            drop(entry)
        }
    }

    private fun settle(entry: SpoolEntry) {
        scope.launch {
            mutex.withLock {
                if (entry.state.value.outcome.failed() && entry.leases.value.isEmpty()) drop(entry)
                evict()
            }
        }
    }

    private fun newEntry(request: SpoolRequest, seed: (File) -> Boolean, transfer: AdmissionTransfer): SpoolEntry {
        directory.mkdirs()
        val final = File(directory, request.key)
        directory.listFiles().orEmpty().filter { keyOf(it) == request.key && it != final }.forEach(File::delete)
        if (final.exists() && !fresh(final)) final.delete()
        if (!final.exists()) {
            val seeded = File(directory, "${request.key}$SEED_SUFFIX")
            if (runCatching { seed(seeded) }.getOrDefault(false) && fresh(seeded) && media(seeded)) seeded.renameTo(final)
            seeded.delete()
        }
        val complete = final.takeIf(File::isFile)?.let { SpoolState.complete(it.length(), policy) }
        val initial = complete ?: SpoolState.start(policy)
        return SpoolEntry(request.key, request, directory, initial, transfer, ++generations, budget.maxConnections, accepts).also { entry ->
            if (complete != null) entry.publish(initial.transferId)
        }
    }

    private fun stale(entry: SpoolEntry): Boolean =
        entry.state.value.outcome == SpoolOutcome.Complete && entry.leases.value.isEmpty() && !fresh(entry.final)

    private fun resumable(state: SpoolState): Boolean =
        state.outcome == SpoolOutcome.Complete || state.outcome == null && state.head?.validator != null

    private suspend fun stop(entry: SpoolEntry): Boolean {
        val driver = entry.transfer ?: return true
        entry.transfer = null
        driver.cancel()
        return withTimeoutOrNull(drainMs) { driver.join() } != null
    }

    private suspend fun retire(entry: SpoolEntry) {
        entry.retire()
        stop(entry)
    }

    private fun drop(entry: SpoolEntry) {
        entries.remove(entry.key, entry)
        entry.retire()
        directory.listFiles().orEmpty().filter { it.name.startsWith(entry.partPrefix) }.forEach(File::delete)
    }

    private fun evict() {
        val files = directory.listFiles().orEmpty().filter(File::isFile).groupBy(::keyOf)
        val tracked = entries.map { (key, entry) -> SpoolUsage(key, entry.state.value, key in currentKeys, entry.lastUsed) }
        val untracked = (files - entries.keys).map { (key, group) ->
            SpoolUsage(key, group.sumOf(File::length), retained = key in currentKeys, lastUsed = group.maxOf(File::lastModified))
        }
        val usages = tracked + untracked
        spoolEvictions(usages, budget.maxBytes, budget.maxFiles).forEach { key ->
            entries.remove(key)?.retire()
            files[key].orEmpty().forEach(File::delete)
        }
        synchronized(transfers) { transfers.entries.removeAll { (key, transfer) -> key !in entries && transfer.role == null } }
    }

    private fun fresh(file: File): Boolean =
        file.isFile && file.length() in 1..policy.maxBytes && clock() - file.lastModified() <= budget.maxAgeMs

    private fun media(file: File): Boolean = runCatching { accepts(file) }.isSuccess

    private fun keyOf(file: File): String = file.name.substringBefore('.')
}

private fun SpoolOutcome?.failed(): Boolean = this == SpoolOutcome.Failed || this == SpoolOutcome.TooLarge

private const val PART_SUFFIX = ".part"
private const val SEED_SUFFIX = ".seed"
private const val HTTP_CLIENT_ERROR = 400
private const val SPOOL_STALL_MS = 5_000L
private const val SPOOL_DRAIN_MS = 250L
