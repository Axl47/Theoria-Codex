@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpUtil
import androidx.media3.datasource.TransferListener
import com.theoriacodex.app.diagnostics.MediaProtocol
import com.theoriacodex.app.diagnostics.MediaTransport
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call

internal const val IDLE_CHUNK_DRAIN_DELAY_MS = 40L
internal const val NUDGED_CHUNK_DRAIN_DELAY_MS = 5L

internal class IdleChunkDrainer(
    private val scope: CoroutineScope,
    private val allowDrain: () -> Boolean,
    internal val idleDelayMs: Long = IDLE_CHUNK_DRAIN_DELAY_MS,
    internal val nudgedDelayMs: Long = NUDGED_CHUNK_DRAIN_DELAY_MS,
) {
    private val active = ConcurrentHashMap.newKeySet<IdleChunkSession>()

    internal fun register(session: IdleChunkSession) {
        active += session
    }

    internal fun unregister(session: IdleChunkSession) {
        active -= session
    }

    internal fun launchMonitor(block: suspend () -> Unit): Job = scope.launch { block() }

    internal fun canDrain(): Boolean = allowDrain()

    internal fun nudge(owner: Any? = null) {
        active.forEach { session ->
            if (owner == null || session.owner === owner) session.nudge()
        }
    }

    fun cancelAll() {
        active.forEach(IdleChunkSession::cancelDrain)
    }

    internal fun activeSessionCount(): Int = active.size

    internal fun drainingSessionCount(): Int = active.count { it.isDraining }
}

internal class IdleCompletingHttpDataSourceFactory(
    private val client: Call.Factory,
    private val drainer: IdleChunkDrainer,
    private val maxChunkBytes: Long = FEED_INITIAL_CACHE_CHUNK_BYTES,
    private val owner: Any? = null,
) : DataSource.Factory {
    override fun createDataSource(): DataSource = IdleCompletingHttpDataSource(client, drainer, maxChunkBytes, owner)
}

private class IdleCompletingHttpDataSource(
    private val client: Call.Factory,
    private val drainer: IdleChunkDrainer,
    private val maxChunkBytes: Long,
    private val owner: Any?,
) : DataSource, MediaTransport {
    private val listeners = CopyOnWriteArrayList<TransferListener>()
    private var activeSession: IdleChunkSession? = null
    private var lastSession: IdleChunkSession? = null

    override val mediaProtocol: MediaProtocol?
        get() = lastSession?.mediaProtocol

    override val openedConnection: Boolean
        get() = lastSession?.openedConnection != false

    override val responseStatus: Int?
        get() = lastSession?.responseStatus

    override val responseContentType: String?
        get() = lastSession?.responseContentType

    override fun addTransferListener(transferListener: TransferListener) {
        if (transferListener !in listeners) listeners += transferListener
        activeSession?.addTransferListener(RelayedTransfers(transferListener, this))
    }

    override fun open(dataSpec: DataSpec): Long {
        val upstream = AbandoningHttpDataSource(client)
        listeners.forEach { listener -> upstream.addTransferListener(RelayedTransfers(listener, this)) }
        val session = IdleChunkSession(upstream, drainer, maxChunkBytes, owner)
        lastSession = session
        return try {
            val opened = session.open(dataSpec)
            activeSession = session
            opened
        } catch (error: Throwable) {
            session.close()
            throw error
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val session = activeSession ?: return C.RESULT_END_OF_INPUT
        return session.read(buffer, offset, length)
    }

    override fun getUri(): Uri? = activeSession?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = activeSession?.responseHeaders.orEmpty()

    override fun close() {
        val session = activeSession
        activeSession = null
        session?.close()
    }
}

internal class IdleChunkSession(
    private val upstream: AbandoningHttpDataSource,
    private val drainer: IdleChunkDrainer,
    private val maxChunkBytes: Long,
    internal val owner: Any? = null,
) {
    private enum class State { PASSTHROUGH, DRAINING, DRAINED, CLOSED }

    private class PackedChunk(val data: ByteArray, var length: Int)

    private data class ResponseMetadata(
        val mediaProtocol: MediaProtocol?,
        val openedConnection: Boolean,
        val responseStatus: Int?,
        val responseContentType: String?,
        val uri: Uri?,
        val responseHeaders: Map<String, List<String>>,
    )

    private val lock = ReentrantLock()
    private val updated = lock.newCondition()
    private val chunks = ArrayList<PackedChunk>()
    private var chunkIndex = 0
    private var chunkOffset = 0
    private var state = State.PASSTHROUGH
    private var inRead = false
    private var passthroughEof = false
    private var upstreamClosed = false
    private var closed = false
    private var drainCancelled = false
    private var drainError: IOException? = null
    private var expectedBodyBytes = C.LENGTH_UNSET.toLong()
    private var passthroughReadBytes = 0L
    @Volatile private var metadata: ResponseMetadata? = null
    @Volatile private var lastReadAtNs = 0L
    private val nudgedSignal = CompletableDeferred<Unit>()
    @Volatile private var monitorJob: Job? = null

    val mediaProtocol: MediaProtocol? get() = metadata?.mediaProtocol ?: upstream.mediaProtocol
    val openedConnection: Boolean get() = metadata?.openedConnection ?: upstream.openedConnection
    val responseStatus: Int? get() = metadata?.responseStatus ?: upstream.responseStatus
    val responseContentType: String? get() = metadata?.responseContentType ?: upstream.responseContentType
    val uri: Uri? get() = metadata?.uri ?: upstream.uri
    val responseHeaders: Map<String, List<String>> get() = metadata?.responseHeaders ?: upstream.responseHeaders
    val isDraining: Boolean get() = lock.withLock { state == State.DRAINING }

    fun addTransferListener(listener: TransferListener) = upstream.addTransferListener(listener)

    fun open(dataSpec: DataSpec): Long {
        val opened = upstream.open(dataSpec)
        val headers = upstream.responseHeaders
        val status = upstream.responseStatus
        metadata = ResponseMetadata(
            mediaProtocol = upstream.mediaProtocol,
            openedConnection = upstream.openedConnection,
            responseStatus = status,
            responseContentType = upstream.responseContentType,
            uri = upstream.uri,
            responseHeaders = headers,
        )
        val bodyLength = strictResponseBodyLength(headers)
        val contentRange = headers.headerValue("Content-Range")
        val documentSize = HttpUtil.getDocumentSize(contentRange)
        val rangeEnd = parseContentRangeEnd(contentRange)
        rejectShortPartialBeforeEnd(status, dataSpec, opened, bodyLength, rangeEnd, documentSize)
        expectedBodyBytes = bodyLength
        if (isDrainEligible(status, dataSpec, bodyLength, documentSize) && drainer.canDrain()) {
            lastReadAtNs = System.nanoTime()
            drainer.register(this)
            monitorJob = drainer.launchMonitor(::watchForPause)
        }
        return opened
    }

    private fun rejectShortPartialBeforeEnd(
        status: Int?,
        dataSpec: DataSpec,
        opened: Long,
        bodyLength: Long,
        rangeEnd: Long?,
        documentSize: Long,
    ) {
        if (status != HTTP_PARTIAL_CONTENT || dataSpec.length == C.LENGTH_UNSET.toLong()) return
        val rangeLength = rangeEnd?.let { end -> (end - dataSpec.position + 1L).takeIf { it >= 0L } } ?: C.LENGTH_UNSET.toLong()
        val knownLength = listOf(bodyLength, rangeLength, opened).filter { it >= 0L }.minOrNull() ?: C.LENGTH_UNSET.toLong()
        if (knownLength !in 0L until dataSpec.length) return
        val reachesDocumentEnd = documentSize >= 0L && dataSpec.position + knownLength == documentSize
        if (!reachesDocumentEnd) {
            throw IOException("Short 206 response ($knownLength < ${dataSpec.length}) before document end")
        }
    }

    private fun isDrainEligible(
        status: Int?,
        dataSpec: DataSpec,
        bodyLength: Long,
        documentSize: Long,
    ): Boolean {
        if (status != HTTP_PARTIAL_CONTENT) return false
        if (dataSpec.length !in 1L..maxChunkBytes || bodyLength !in 1L..maxChunkBytes) return false
        if (bodyLength > dataSpec.length) return false
        return bodyLength == dataSpec.length || (documentSize >= 0L && dataSpec.position + bodyLength == documentSize)
    }

    fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val usePassthrough = lock.withLock {
            if (state == State.PASSTHROUGH) {
                inRead = true
                true
            } else {
                false
            }
        }
        if (usePassthrough) return readPassthrough(buffer, offset, length)
        return readBuffered(buffer, offset, length)
    }

    private fun readPassthrough(buffer: ByteArray, offset: Int, length: Int): Int {
        var count = 0
        return try {
            count = upstream.read(buffer, offset, length)
            count
        } finally {
            lastReadAtNs = System.nanoTime()
            lock.withLock {
                if (count > 0) {
                    passthroughReadBytes += count.toLong()
                    if (expectedBodyBytes > 0L && passthroughReadBytes >= expectedBodyBytes) {
                        passthroughEof = true
                    }
                } else if (count == C.RESULT_END_OF_INPUT) {
                    passthroughEof = true
                }
                inRead = false
            }
        }
    }

    private fun readBuffered(buffer: ByteArray, offset: Int, length: Int): Int {
        lock.withLock {
            while (true) {
                val copied = copyFromBuffered(buffer, offset, length)
                if (copied > 0) return copied
                if (state == State.DRAINING) {
                    awaitDrainUpdate()
                    continue
                }
                drainError?.let { error ->
                    drainError = null
                    throw error
                }
                return C.RESULT_END_OF_INPUT
            }
        }
    }

    private fun copyFromBuffered(buffer: ByteArray, offset: Int, length: Int): Int {
        if (chunkIndex >= chunks.size) return 0
        val chunk = chunks[chunkIndex]
        val available = chunk.length - chunkOffset
        if (available <= 0) return 0
        val take = minOf(length, available)
        System.arraycopy(chunk.data, chunkOffset, buffer, offset, take)
        chunkOffset += take
        if (chunkOffset >= chunk.data.size || (state != State.DRAINING && chunkOffset >= chunk.length)) {
            chunks[chunkIndex] = EMPTY_CHUNK
            chunkIndex += 1
            chunkOffset = 0
        }
        return take
    }

    private fun awaitDrainUpdate() {
        try {
            updated.await()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException()
        }
    }

    private suspend fun watchForPause() {
        val delayMs = drainer.idleDelayMs
        val delayNs = delayMs * NANOS_PER_MS
        val nudgedNs = minOf(drainer.nudgedDelayMs, delayMs) * NANOS_PER_MS
        try {
            while (true) {
                if (shouldStopMonitoring()) return
                val lastRead = lastReadAtNs
                val isNudged = nudgedSignal.isCompleted
                val targetDelayNs = if (isNudged) nudgedNs else delayNs
                val elapsedNs = System.nanoTime() - lastRead
                if (elapsedNs < targetDelayNs) {
                    awaitPauseOrNudge(((targetDelayNs - elapsedNs) / NANOS_PER_MS).coerceAtLeast(1L), isNudged)
                    continue
                }
                if (tryEnterDraining(targetDelayNs)) {
                    drainRemaining()
                    return
                }
                val retryNudged = nudgedSignal.isCompleted
                val retryMs = (if (retryNudged) drainer.nudgedDelayMs else delayMs).coerceAtLeast(1L)
                awaitPauseOrNudge(retryMs, retryNudged)
            }
        } finally {
            drainer.unregister(this)
        }
    }

    private suspend fun awaitPauseOrNudge(waitMs: Long, wasNudged: Boolean) {
        if (wasNudged) {
            delay(waitMs)
        } else {
            withTimeoutOrNull(waitMs) { nudgedSignal.await() }
        }
    }

    private fun shouldStopMonitoring(): Boolean {
        if (!drainer.canDrain()) return true
        return lock.withLock { closed || drainCancelled || state != State.PASSTHROUGH || passthroughEof }
    }

    private fun tryEnterDraining(delayNs: Long): Boolean {
        if (!drainer.canDrain()) return false
        return lock.withLock {
            if (closed || drainCancelled || inRead || state != State.PASSTHROUGH || passthroughEof) return false
            if (System.nanoTime() - lastReadAtNs < delayNs) return false
            state = State.DRAINING
            true
        }
    }

    private fun drainRemaining() {
        val remainingLimit = lock.withLock {
            (expectedBodyBytes - passthroughReadBytes).coerceAtLeast(0L).coerceAtMost(maxChunkBytes)
        }
        var error: IOException? = null
        var completed = false
        try {
            val result = runCatchingPreservingCancellation { drainUntilLimit(remainingLimit) }
            completed = result.getOrDefault(false)
            result.exceptionOrNull()?.let { failure ->
                error = (failure as? IOException) ?: IOException("Idle chunk drain failed", failure)
            }
        } finally {
            finishDrain(completed, error)
        }
    }

    private fun drainUntilLimit(remainingLimit: Long): Boolean {
        val scratch = ByteArray(PACKED_CHUNK_BYTES)
        var drained = 0L
        while (drained < remainingLimit) {
            if (isDrainAborted()) {
                upstream.cancelActiveCall()
                return false
            }
            val want = minOf(scratch.size, (remainingLimit - drained).toInt())
            val read = upstream.read(scratch, 0, want)
            if (read == C.RESULT_END_OF_INPUT) return false
            if (read > 0) {
                drained += read.toLong()
                appendDrained(scratch, read)
            }
        }
        return !isDrainAborted()
    }

    private fun finishDrain(completed: Boolean, error: IOException?) {
        runCatching { upstream.close() }
        lock.withLock {
            upstreamClosed = true
            if (!closed && !completed) {
                drainError = error ?: IOException("Idle chunk drain interrupted before end of chunk")
            }
            state = if (closed) State.CLOSED else State.DRAINED
            if (closed) chunks.clear()
            updated.signalAll()
        }
    }

    private fun appendDrained(src: ByteArray, length: Int) {
        lock.withLock {
            if (closed) return
            var srcOffset = 0
            while (srcOffset < length) {
                val tailIndex = chunks.lastIndex
                val tail = if (tailIndex >= chunkIndex) chunks[tailIndex] else null
                if (tail != null && tail !== EMPTY_CHUNK && tail.length < tail.data.size) {
                    val copy = minOf(length - srcOffset, tail.data.size - tail.length)
                    System.arraycopy(src, srcOffset, tail.data, tail.length, copy)
                    tail.length += copy
                    srcOffset += copy
                } else {
                    val fresh = PackedChunk(ByteArray(PACKED_CHUNK_BYTES), 0)
                    val copy = minOf(length - srcOffset, fresh.data.size)
                    System.arraycopy(src, srcOffset, fresh.data, 0, copy)
                    fresh.length = copy
                    chunks += fresh
                    srcOffset += copy
                }
            }
            updated.signalAll()
        }
    }

    private fun isDrainAborted(): Boolean = lock.withLock { closed || drainCancelled }

    internal fun nudge() {
        nudgedSignal.complete(Unit)
    }

    fun cancelDrain() {
        val wasDraining = lock.withLock {
            drainCancelled = true
            state == State.DRAINING
        }
        monitorJob?.cancel()
        if (wasDraining) upstream.cancelActiveCall()
    }

    fun close() {
        drainer.unregister(this)
        monitorJob?.cancel()
        val (wasDraining, shouldCloseUpstream) = lock.withLock {
            closed = true
            drainCancelled = true
            chunks.clear()
            if (state == State.DRAINING) {
                updated.signalAll()
                true to false
            } else {
                val closeNow = !upstreamClosed
                upstreamClosed = true
                state = State.CLOSED
                updated.signalAll()
                false to closeNow
            }
        }
        if (wasDraining) {
            upstream.cancelActiveCall()
            awaitUpstreamClosed()
        } else if (shouldCloseUpstream) {
            upstream.close()
        }
    }

    private fun awaitUpstreamClosed() {
        var interrupted = false
        lock.withLock {
            while (!upstreamClosed) {
                try {
                    updated.await()
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }

    private companion object {
        val EMPTY_CHUNK = PackedChunk(ByteArray(0), 0)
        const val PACKED_CHUNK_BYTES = 16 * 1024
        const val HTTP_PARTIAL_CONTENT = 206
        const val NANOS_PER_MS = 1_000_000L
    }
}

internal fun strictResponseBodyLength(headers: Map<String, List<String>>): Long {
    if (headers.hasNonIdentityHeader("Content-Encoding") || headers.hasNonIdentityHeader("Transfer-Encoding")) {
        return C.LENGTH_UNSET.toLong()
    }
    val parsed = headers.allHeaderValues("Content-Length")
        .flatMap { value -> value.split(',') }
        .map { it.trim() }
        .filter { it.isNotEmpty() }
    if (parsed.isEmpty()) return C.LENGTH_UNSET.toLong()
    val lengths = parsed.map { it.toLongOrNull()?.takeIf { n -> n >= 0L } ?: return C.LENGTH_UNSET.toLong() }
    return if (lengths.distinct().size == 1) lengths.first() else C.LENGTH_UNSET.toLong()
}

private fun parseContentRangeEnd(header: String?): Long? {
    val trimmed = header?.trim() ?: return null
    if (!trimmed.startsWith("bytes ", ignoreCase = true)) return null
    val range = trimmed.substring(CONTENT_RANGE_PREFIX_LENGTH).substringBefore('/').trim()
    val dash = range.indexOf('-')
    if (dash <= 0) return null
    val start = range.substring(0, dash).toLongOrNull() ?: return null
    val end = range.substring(dash + 1).toLongOrNull() ?: return null
    return if (end >= start) end else null
}

private const val CONTENT_RANGE_PREFIX_LENGTH = 6

private fun Map<String, List<String>>.allHeaderValues(name: String): List<String> =
    entries.filter { (header, _) -> header.equals(name, ignoreCase = true) }.flatMap { it.value }

private fun Map<String, List<String>>.hasNonIdentityHeader(name: String): Boolean =
    allHeaderValues(name)
        .flatMap { value -> value.split(',') }
        .map { it.trim() }
        .any { it.isNotEmpty() && !it.equals("identity", ignoreCase = true) }
