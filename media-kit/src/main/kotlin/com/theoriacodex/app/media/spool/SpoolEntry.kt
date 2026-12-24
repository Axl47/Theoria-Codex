package com.theoriacodex.app.media.spool

import com.theoriacodex.app.diagnostics.NetworkUsage
import com.theoriacodex.app.media.MediaHttpException
import com.theoriacodex.app.media.admission.AdmissionConsumer
import com.theoriacodex.app.media.admission.AdmissionReservation
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.AdmissionTransfer
import com.theoriacodex.app.media.validateOfflineMediaFile
import com.theoriacodex.app.viewer.LONGEST_BURST_RETRY_MS
import com.theoriacodex.sources.http.retryAfterMs
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal val entryMonitorDepth: ThreadLocal<Int> = ThreadLocal.withInitial { 0 }

internal class SpoolRequest(
    val url: String,
    val headers: Map<String, String>,
    val usage: NetworkUsage.Stack = NetworkUsage.Stack.DOWNLOAD,
    val recordsRateLimits: Boolean = true,
) {
    val key: String = MessageDigest.getInstance("SHA-256")
        .digest(
            (listOf(url) + headers
                .map { (name, value) -> "${name.lowercase(Locale.ROOT)}: $value" }.sorted()).joinToString("\n").toByteArray(),
        )
        .toHexString()
}

internal data class SpoolBudget(
    val maxBytes: Long = 512L * 1024 * 1024,
    val maxFiles: Int = 256,
    val maxAgeMs: Long = 24 * 60 * 60_000L,
    val maxConnections: Int = 4,
)

internal enum class SpoolOrigin { STARTED, JOINED, COMPLETE }

internal class SpoolLease internal constructor(
    internal val entry: SpoolEntry,
    private val consumer: AdmissionConsumer?,
    internal val hold: suspend () -> Unit,
    val origin: SpoolOrigin,
    internal val recordsRateLimits: Boolean,
    private val discarder: suspend (SpoolEntry, Long) -> Unit,
) {
    init {
        consumer?.counts = { entry.state.value.outcome == null }
    }

    internal val look: Boolean get() = consumer == null

    var role: AdmissionRole
        get() = checkNotNull(consumer).role
        set(value) {
            checkNotNull(consumer).role = value
            entry.updateConnections()
        }

    internal val admissionRole: AdmissionRole? get() = consumer?.role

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

    internal fun close() {
        consumer?.close()
    }

    suspend fun discard(view: SpoolView) = discarder(entry, view.transferId)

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
    class Http(val code: Int, val headers: Map<String, List<String>> = emptyMap()) : SpoolFailure("The media host answered HTTP $code") {
        val outlastsPause: Boolean get() = (headers.retryAfterMs(System.currentTimeMillis()) ?: 0L) > LONGEST_BURST_RETRY_MS
    }

    class TooLarge(maxBytes: Long) : SpoolFailure("Media exceeds its $maxBytes-byte limit")

    class Transport(cause: IOException) : SpoolFailure(cause.message ?: "The media download failed", cause)

    class Trickle : SpoolFailure("The media host sends too slowly to finish")

    companion object {
        fun of(failure: IOException): SpoolFailure = when (failure) {
            is SpoolFailure -> failure
            is MediaHttpException -> if (failure.code >= HTTP_CLIENT_ERROR) Http(failure.code) else Transport(failure)
            else -> Transport(failure)
        }
    }
}

fun Throwable.isTrickledDownload(): Boolean = this is SpoolFailure.Trickle

internal class SpoolEntry(
    val key: String,
    val request: SpoolRequest,
    private val directory: File,
    initial: SpoolState,
    val admission: AdmissionTransfer,
    generation: Long,
    private val maxConnections: Int,
    private val stateLock: Any = Any(),
    val final: File = File(directory, key),
    private val accepts: (File) -> Unit = ::validateOfflineMediaFile,
) {
    val state = MutableStateFlow(initial)
    val connections = MutableStateFlow(1)
    val onScreen = MutableStateFlow(false)
    val finalFile = MutableStateFlow<File?>(null)
    val leases = MutableStateFlow(emptyList<SpoolLease>())
    @Volatile
    var transfer: Job? = null
    var lastUsed = 0L

    private val rejectedTransfer = AtomicLong()

    val recordsRateLimits: Boolean get() = leases.value.let { current -> current.isEmpty() || current.any(SpoolLease::recordsRateLimits) }

    val rejection: Long? get() = rejectedTransfer.get().takeIf { it > 0 }

    fun reject(transferId: Long) {
        rejectedTransfer.accumulateAndGet(transferId, ::maxOf)
    }

    @Volatile
    private var finishedTransfer: Long? = null
    private var retired = false
    val partPrefix = "$key.$generation."

    fun part(transferId: Long): File = File(directory, "$partPrefix$transferId$PART_SUFFIX")

    fun owns(file: File): Boolean =
        file.name.startsWith(partPrefix) || finalFile.value != null && file == final

    fun updateConnections() = synchronized(connections) {
        val roles = leases.value.mapNotNull(SpoolLease::admissionRole)
        connections.value = if (AdmissionRole.ACTIVE in roles) maxConnections else 1
        onScreen.value = roles.any(AdmissionRole::onScreen)
    }

    suspend fun <T> withTurn(reservation: AdmissionReservation?, step: suspend () -> T): T {
        while (true) {
            if (held()) {
                reservation?.cancel()
                awaitHolds()
            }
            val granted = admission.withTurn(reservation) { if (held()) null else Granted(step()) }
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

    fun endAttempt(transferId: Long, cause: () -> SpoolFailure = ::discardedAttempt): Boolean = step { current ->
        when {
            current.transferId != transferId -> current to false
            current.outcome == null -> current.lost(cause()) to true
            else -> current to true
        }
    }.second

    fun loseUnpublished() {
        update { if (finalFile.value == null && it.outcome == SpoolOutcome.Complete) it.lost(discardedAttempt()) else it }
    }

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
        directory.listFiles().orEmpty().filter { it.name.startsWith(partPrefix) && it != current && it != final }.forEach(File::delete)
    }

    fun finish(state: SpoolState) {
        withMonitor {
            if (retired || finalFile.value != null) return
            val part = part(state.transferId)
            try {
                if (part.length() != state.totalLength) throw IOException("The finished download is missing bytes")
                accepts(part)
                if (!part.renameTo(final)) throw IOException("The finished download could not be kept")
                deleteStaleParts()
                publish(state.transferId)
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

private fun discardedAttempt() = SpoolFailure.Transport(IOException("The media file was discarded"))

private const val PART_SUFFIX = ".part"
private const val HTTP_CLIENT_ERROR = 400
