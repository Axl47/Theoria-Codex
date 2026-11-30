package com.theoriacodex.app.media.spool

import com.theoriacodex.app.diagnostics.NetworkUsage
import com.theoriacodex.app.media.MediaHttpException
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.AdmissionTransfer
import com.theoriacodex.app.media.admission.MediaAdmission
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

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

internal class SpoolLease internal constructor(
    internal val entry: SpoolEntry,
    role: AdmissionRole,
    internal val hold: suspend () -> Unit,
) {
    private val consumer = entry.admission.join(role)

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
        val state = entry.state.first { it.outcome != null }
        return when (state.outcome) {
            SpoolOutcome.Complete -> entry.finalFile.filterNotNull().first()
            SpoolOutcome.TooLarge -> throw SpoolFailure.TooLarge(state.policy.maxBytes)
            else -> throw entry.failure ?: SpoolFailure.Transport(IOException("The media download failed"))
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
            is MediaHttpException -> Http(failure.code)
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
) {
    val state = MutableStateFlow(initial)
    val connections = MutableStateFlow(1)
    val onScreen = MutableStateFlow(false)
    val finalFile = MutableStateFlow<File?>(null)
    val leases = mutableListOf<SpoolLease>()
    var transfer: Job? = null
    var lastUsed = 0L

    @Volatile
    var failure: SpoolFailure? = null
    private var maxConnections = 1

    val final: File get() = File(directory, key)

    fun part(transferId: Long): File = File(directory, "$key.$transferId$PART_SUFFIX")

    fun configure(maxConnections: Int) {
        this.maxConnections = maxConnections
        updateConnections()
    }

    fun updateConnections() {
        val roles = synchronized(leases) { leases.map(SpoolLease::role) }
        connections.value = if (AdmissionRole.ACTIVE in roles) maxConnections else 1
        onScreen.value = roles.any(AdmissionRole::onScreen)
    }

    suspend fun <T> withTurn(step: suspend () -> T): T {
        val holds = synchronized(leases) { leases.map(SpoolLease::hold) }
        merge(flow { holds.forEach { it() }; emit(Unit) }, onScreen.filter { it }.map { }).first()
        return admission.withTurn(step)
    }

    inline fun <R> step(change: (SpoolState) -> Pair<SpoolState, R>): Pair<SpoolState, R> {
        while (true) {
            val old = state.value
            val (next, result) = change(old)
            if (state.compareAndSet(old, next)) return next to result
        }
    }

    inline fun update(change: (SpoolState) -> SpoolState): SpoolState = step { change(it) to Unit }.first

    fun finish(transferId: Long) = synchronized(this) {
        val part = part(transferId)
        if (finalFile.value == null && (part.exists() || part.createNewFile()) && part.renameTo(final)) finalFile.value = final
    }

    fun openForRead(transferId: Long): RandomAccessFile = try {
        RandomAccessFile(finalFile.value ?: part(transferId), "r")
    } catch (missing: FileNotFoundException) {
        finalFile.value?.let { RandomAccessFile(it, "r") } ?: throw missing
    }
}

internal class MediaSpool(
    private val directory: File,
    client: OkHttpClient,
    private val policy: SpoolPolicy = SpoolPolicy(),
    private val budget: SpoolBudget = SpoolBudget(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    stallMs: Long = SPOOL_STALL_MS,
    private val admission: MediaAdmission = MediaAdmission.shared,
) {
    private val client = client.newBuilder().readTimeout(stallMs, TimeUnit.MILLISECONDS).build()
    private val mutex = Mutex()
    private val entries = mutableMapOf<String, SpoolEntry>()
    private var currentKeys = emptySet<String>()

    suspend fun <T> open(
        request: SpoolRequest,
        role: AdmissionRole,
        seed: (File) -> Boolean = { false },
        hold: suspend () -> Unit = {},
        block: suspend (SpoolLease) -> T,
    ): T {
        val lease = attach(request, role, seed, hold)
        try {
            return block(lease)
        } finally {
            withContext(NonCancellable) { detach(lease) }
        }
    }

    suspend fun markCurrent(keys: Collection<String>) = mutex.withLock { currentKeys = keys.toSet() }

    suspend fun completedFile(key: String): File? = withContext(Dispatchers.IO) {
        mutex.withLock {
            entries[key]?.finalFile?.value ?: File(directory, key).takeIf(::fresh)
        }
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val held = entries.filterValues(::retained).keys
            entries.keys.retainAll(held)
            directory.listFiles().orEmpty().filterNot { keyOf(it) in held }.forEach(File::delete)
        }
    }

    suspend fun byteCount(): Long = withContext(Dispatchers.IO) {
        mutex.withLock { directory.listFiles().orEmpty().filter(File::isFile).sumOf(File::length) }
    }

    private suspend fun attach(request: SpoolRequest, role: AdmissionRole, seed: (File) -> Boolean, hold: suspend () -> Unit): SpoolLease =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val existing = entries[request.key]?.takeUnless { it.state.value.outcome.failed() }
                val entry = existing ?: newEntry(request, seed).also { entries[request.key] = it }
                val lease = SpoolLease(entry, role, hold)
                entry.update(SpoolState::attach)
                synchronized(entry.leases) { entry.leases += lease }
                entry.lastUsed = clock()
                entry.configure(budget.maxConnections)
                if (entry.state.value.outcome == null && entry.transfer?.isActive != true) {
                    entry.transfer = scope.launch { SpoolTransfer(entry, client) { settle(entry) }.run() }
                }
                lease
            }
        }

    private suspend fun detach(lease: SpoolLease) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val entry = lease.entry
            val idle = synchronized(entry.leases) {
                entry.leases -= lease
                entry.leases.isEmpty()
            }
            lease.close()
            entry.update(SpoolState::detach)
            entry.updateConnections()
            entry.lastUsed = clock()
            if (idle) {
                entry.transfer?.cancel()
                entry.transfer = null
                if (!resumable(entry.state.value) && entries[entry.key] === entry) drop(entry)
            }
            evict()
        }
    }

    private fun settle(entry: SpoolEntry) {
        scope.launch {
            mutex.withLock {
                if (entry.state.value.outcome.failed() && synchronized(entry.leases) { entry.leases.isEmpty() }) drop(entry)
                evict()
            }
        }
    }

    private fun newEntry(request: SpoolRequest, seed: (File) -> Boolean): SpoolEntry {
        directory.mkdirs()
        val final = File(directory, request.key)
        directory.listFiles().orEmpty().filter { keyOf(it) == request.key && it != final }.forEach(File::delete)
        if (final.exists() && !fresh(final)) final.delete()
        if (!final.exists() && runCatching { seed(final) }.getOrDefault(false) && !fresh(final)) final.delete()
        val complete = final.takeIf(File::isFile)?.let { SpoolState.complete(it.length(), policy) }
        return SpoolEntry(request.key, request, directory, complete ?: SpoolState.start(policy), admission.transfer()).also { entry ->
            if (complete != null) entry.finalFile.value = final
        }
    }

    private fun resumable(state: SpoolState): Boolean =
        state.outcome == SpoolOutcome.Complete || state.outcome == null && state.head?.validator != null

    private fun drop(entry: SpoolEntry) {
        entries.remove(entry.key, entry)
        directory.listFiles().orEmpty().filter { keyOf(it) == entry.key }.forEach(File::delete)
    }

    private fun retained(entry: SpoolEntry): Boolean = entry.key in currentKeys || entry.state.value.held

    private fun evict() {
        val files = directory.listFiles().orEmpty().filter(File::isFile).groupBy(::keyOf)
        val tracked = entries.map { (key, entry) -> SpoolUsage(key, entry.state.value, key in currentKeys, entry.lastUsed) }
        val untracked = (files - entries.keys).map { (key, group) ->
            SpoolUsage(key, group.sumOf(File::length), retained = key in currentKeys, lastUsed = group.maxOf(File::lastModified))
        }
        val usages = tracked + untracked
        spoolEvictions(usages, budget.maxBytes, budget.maxFiles).forEach { key ->
            entries.remove(key)
            files[key].orEmpty().forEach(File::delete)
        }
    }

    private fun fresh(file: File): Boolean =
        file.isFile && file.length() in 1..policy.maxBytes && clock() - file.lastModified() <= budget.maxAgeMs

    private fun keyOf(file: File): String = file.name.substringBefore('.')
}

private fun SpoolOutcome?.failed(): Boolean = this == SpoolOutcome.Failed || this == SpoolOutcome.TooLarge

private const val PART_SUFFIX = ".part"
private const val SPOOL_STALL_MS = 5_000L
