@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import com.theoriacodex.app.diagnostics.MediaProtocol
import com.theoriacodex.app.diagnostics.MediaTransport
import com.theoriacodex.sources.http.header
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import okhttp3.OkHttpClient

const val FIRST_SCREEN_PREFETCH_CARDS = 6
internal const val FIRST_SCREEN_HEAD_BYTES = FEED_VIDEO_PREFETCH_BYTES

internal class InFlightVideoHead(
    private val work: VideoTransfers.Transfer,
    private val now: () -> Long,
) {
    private val cacheKey get() = work.key
    private val request get() = work.request
    private val maxBytes get() = work.bytes
    private enum class State { PENDING, ADOPTED, DONE }

    private class ByteChunk(val data: ByteArray, var length: Int = 0)

    private val lock = ReentrantLock()
    private val updated = lock.newCondition()
    val adoptedSignal = CompletableDeferred<Unit>()
    private var state = State.PENDING
    private var deadline = 0L
    private var headersReady = false
    private var eof = false
    private var failure: IOException? = null
    private var closedByAdopter = false
    private var status = 0
    private var headers: Map<String, List<String>> = emptyMap()
    private var finalUri: Uri? = null
    lateinit var range: VideoRange
        private set
    private var transport: MediaTransport? = null
    private val chunks = ArrayList<ByteChunk>()
    private var totalWritten = 0L

    val mediaProtocol: MediaProtocol? get() = transport?.mediaProtocol
    val openedConnection: Boolean get() = transport?.openedConnection != false
    val responseStatus: Int? get() = status.takeIf { it > 0 }
    val responseContentType: String? get() = headers.header("Content-Type")
    val responseHeaders: Map<String, List<String>> get() = headers
    val uri: Uri? get() = finalUri
    val isAdopted: Boolean get() = lock.withLock { state == State.ADOPTED }

    fun tryAdopt(): Boolean = lock.withLock {
        if (state != State.PENDING) return false
        state = State.ADOPTED
        deadline = now() + CLAIM_TIMEOUT_NS
        adoptedSignal.complete(Unit)
        true
    }

    fun finish() = lock.withLock {
        if (state != State.ADOPTED) {
            state = State.DONE
            chunks.clear()
        }
        eof = true
        updated.signalAll()
    }

    fun closeByAdopter() {
        lock.withLock {
            closedByAdopter = true
            chunks.clear()
            updated.signalAll()
        }
        work.abandon()
    }

    fun awaitHeaders(): Boolean = lock.withLock {
        while (!headersReady && !eof && !closedByAdopter) if (!awaitUpdate()) return false
        headersReady && !closedByAdopter
    }

    private fun awaitUpdate(): Boolean = try {
        if (totalWritten == 0L) {
            val remaining = deadline - now()
            remaining > 0 && updated.awaitNanos(remaining) > 0
        } else {
            updated.await()
            true
        }
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        throw InterruptedIOException()
    }

    fun readAt(cursor: Cursor, buffer: ByteArray, offset: Int, length: Int): Int = lock.withLock {
        while (cursor.position >= totalWritten && !eof && !closedByAdopter) {
            if (!awaitUpdate()) {
                work.cancel()
                throw IOException("Timed out waiting for the first video byte")
            }
        }
        if (closedByAdopter) throw IOException("Closed video head")
        if (cursor.position < totalWritten) return copyBuffered(cursor, buffer, offset, length)
        failure?.let { throw it }
        return C.RESULT_END_OF_INPUT
    }

    private fun copyBuffered(cursor: Cursor, buffer: ByteArray, offset: Int, length: Int): Int {
        val chunk = chunks[cursor.chunkIndex]
        val available = chunk.length - cursor.chunkOffset
        val take = minOf(length, available)
        System.arraycopy(chunk.data, cursor.chunkOffset, buffer, offset, take)
        cursor.chunkOffset += take
        cursor.position += take
        if (cursor.chunkOffset >= chunk.data.size) {
            chunks[cursor.chunkIndex] = EMPTY_CHUNK
            cursor.chunkIndex += 1
            cursor.chunkOffset = 0
        }
        return take
    }

    suspend fun fetchAndCommit(
        client: OkHttpClient,
        cache: Cache,
        onPrefetched: (cacheKey: String) -> Unit,
        connections: VideoHostConnections,
    ): Boolean {
        if (skip(cache)) return false
        connections.awaitReusableSlot(request.location, adoptedSignal)
        if (skip(cache)) return false
        val source = ProgressiveVideoHttp(client, speculative = true, transfer = work)
        val spec = DataSpec.Builder().setUri(request.location).setLength(maxBytes).setHttpRequestHeaders(request.headers).build()
        try {
            source.open(spec)
            lock.withLock {
                status = checkNotNull(source.responseStatus)
                headers = source.responseHeaders
                finalUri = source.uri
                range = source.range
                transport = source
                headersReady = true
                updated.signalAll()
            }
            val scratch = ByteArray(CHUNK_READ_BYTES)
            while (!isStopped()) {
                val count = source.read(scratch, 0, scratch.size)
                if (count == C.RESULT_END_OF_INPUT) break
                if (!appendBytes(scratch, count)) return false
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            source.cancelActiveCall()
            recordFailure(error)
            return false
        } finally {
            source.close()
        }
        return transitionAfterDownload() && work.job.isActive && commitToCache(cache, onPrefetched)
    }

    private fun skip(cache: Cache): Boolean {
        if (isAdopted) return false
        if (cache.getCachedLength(cacheKey, 0L, maxBytes) > 0L) return !isAdopted
        val span = cache.startReadWriteNonBlocking(cacheKey, 0L, 1L)
        if (span?.isHoleSpan == true) {
            cache.releaseHoleSpan(span)
            return false
        }
        return !isAdopted
    }

    private fun isStopped(): Boolean = lock.withLock { !work.job.isActive || closedByAdopter }

    private fun appendBytes(source: ByteArray, count: Int): Boolean = lock.withLock {
        if (!work.job.isActive || closedByAdopter) return false
        if (state == State.ADOPTED && totalWritten == 0L && now() >= deadline) throw IOException("Late first video byte")
        var offset = 0
        var left = count
        while (left > 0) {
            val tail = chunks.lastOrNull()?.takeIf { it.length < it.data.size }
                ?: ByteChunk(ByteArray(CHUNK_READ_BYTES)).also { chunks += it }
            val copy = minOf(left, tail.data.size - tail.length)
            System.arraycopy(source, offset, tail.data, tail.length, copy)
            tail.length += copy
            offset += copy
            left -= copy
        }
        totalWritten += count
        updated.signalAll()
        true
    }

    private fun transitionAfterDownload(): Boolean = lock.withLock {
        eof = true
        val commit = state == State.PENDING && totalWritten > 0L
        if (state == State.PENDING) state = State.DONE
        updated.signalAll()
        commit
    }

    private fun recordFailure(error: Throwable) {
        val io = (error as? IOException) ?: IOException(error)
        lock.withLock {
            failure = io
            eof = true
            if (state == State.PENDING) {
                state = State.DONE
                chunks.clear()
            }
            updated.signalAll()
        }
    }

    private fun commitToCache(cache: Cache, onPrefetched: (cacheKey: String) -> Unit): Boolean {
        val snapshot = lock.withLock { chunks.toList() }
        val total = snapshot.sumOf { it.length.toLong() }
        val commitUri = finalUri ?: videoLocationToUri(request.location)
        val commitHeaders = headers
        if (total <= 0L) return false
        val upstream = VideoChunkSource.Factory { MemoryHeadDataSource(snapshot, commitHeaders, commitUri, total, range) }
        val source = videoCacheDataSourceFactory(
            cache = cache,
            upstream = upstream,
            blockOnCache = true,
            lockChunkBytes = VIDEO_CACHE_CHUNK_BYTES,
            yieldToWriters = true,
        ).createDataSource()
        val spec = DataSpec.Builder()
            .setUri(commitUri)
            .setKey(cacheKey)
            .setLength(total)
            .setFlags(DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION)
            .build()
        return try {
            readThrough(source, spec)
            onPrefetched(cacheKey)
            true
        } catch (_: IOException) {
            false
        } finally {
            finish()
        }
    }

    internal class Cursor {
        var chunkIndex = 0
        var chunkOffset = 0
        var position = 0L
    }

    private class MemoryHeadDataSource(
        private val chunks: List<ByteChunk>,
        private val headers: Map<String, List<String>>,
        private val sourceUri: Uri,
        private val total: Long,
        override val range: VideoRange,
    ) : VideoChunkSource {
        override val mediaProtocol: MediaProtocol? = null
        override val openedConnection = false
        private var chunkIndex = 0
        private var chunkOffset = 0
        private var remaining = 0L

        override fun addTransferListener(transferListener: TransferListener) = Unit

        override fun open(dataSpec: DataSpec): Long {
            chunkIndex = 0
            chunkOffset = 0
            var skip = dataSpec.position
            while (skip > 0L && chunkIndex < chunks.size) {
                val chunk = chunks[chunkIndex]
                if (skip < chunk.length) {
                    chunkOffset = skip.toInt()
                    skip = 0L
                } else {
                    skip -= chunk.length
                    chunkIndex += 1
                }
            }
            val available = (total - dataSpec.position).coerceAtLeast(0L)
            remaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) minOf(available, dataSpec.length) else available
            return remaining
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (remaining <= 0L || chunkIndex >= chunks.size) return C.RESULT_END_OF_INPUT
            val chunk = chunks[chunkIndex]
            val available = minOf(chunk.length - chunkOffset, remaining.toInt())
            val take = minOf(length, available)
            System.arraycopy(chunk.data, chunkOffset, buffer, offset, take)
            chunkOffset += take
            remaining -= take
            if (chunkOffset >= chunk.length) {
                chunkIndex += 1
                chunkOffset = 0
            }
            return take
        }

        override fun getUri(): Uri = sourceUri

        override fun getResponseHeaders(): Map<String, List<String>> = headers

        override fun close() = Unit
    }

    private companion object {
        val EMPTY_CHUNK = ByteChunk(ByteArray(0), 0)
        const val CLAIM_TIMEOUT_NS = 1_200_000_000L
        const val CHUNK_READ_BYTES = 16 * 1024
    }
}

internal class AdoptingHttpDataSource(
    private val claim: PlaybackClaim,
    private val delegate: VideoChunkSource,
) : VideoChunkSource {
    override val range: VideoRange get() = adopted?.range ?: delegate.range
    private val listeners = ArrayList<TransferListener>()
    private var adopted: InFlightVideoHead? = null
    private var adoptedSpec: DataSpec? = null
    private var cursor = InFlightVideoHead.Cursor()
    private var adoptedLimit = Long.MAX_VALUE
    private var usingDelegate = false

    override val mediaProtocol: MediaProtocol?
        get() = adopted?.mediaProtocol ?: delegate.mediaProtocol

    override val openedConnection: Boolean
        get() = adopted?.openedConnection ?: delegate.openedConnection

    override val joinedInFlight: Boolean
        get() = adopted != null

    override val responseStatus: Int?
        get() = adopted?.responseStatus ?: delegate.responseStatus

    override val responseContentType: String?
        get() = adopted?.responseContentType ?: delegate.responseContentType

    override fun addTransferListener(transferListener: TransferListener) {
        if (transferListener !in listeners) listeners += transferListener
        delegate.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val candidate = findAdoptableHead(dataSpec)
        if (candidate != null) return openAdopted(candidate, dataSpec)
        adopted = null
        adoptedSpec = null
        usingDelegate = true
        return delegate.open(dataSpec)
    }

    private fun findAdoptableHead(dataSpec: DataSpec): InFlightVideoHead? {
        val candidate = claim.take() ?: return null
        var joined = false
        try {
            joined = dataSpec.position == 0L && dataSpec.customData !== OmitVideoRange && candidate.awaitHeaders()
            return candidate.takeIf { joined }
        } finally {
            if (!joined) candidate.closeByAdopter()
        }
    }

    private fun openAdopted(candidate: InFlightVideoHead, dataSpec: DataSpec): Long {
        adopted = candidate
        adoptedSpec = dataSpec
        cursor = InFlightVideoHead.Cursor()
        adoptedLimit = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else Long.MAX_VALUE
        usingDelegate = false
        listeners.forEach { it.onTransferInitializing(this, dataSpec, false) }
        listeners.forEach { it.onTransferStart(this, dataSpec, false) }
        return minOf(candidate.range.length, adoptedLimit)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val head = adopted ?: return delegate.read(buffer, offset, length)
        if (length == 0) return 0
        val remaining = adoptedLimit - cursor.position
        if (remaining <= 0L) return C.RESULT_END_OF_INPUT
        val want = minOf(length.toLong(), remaining).toInt()
        val read = head.readAt(cursor, buffer, offset, want)
        if (read > 0) {
            adoptedSpec?.let { spec -> listeners.forEach { it.onBytesTransferred(this, spec, false, read) } }
            return read
        }
        return C.RESULT_END_OF_INPUT
    }

    override fun getUri(): Uri? = adopted?.uri ?: delegate.uri

    override fun getResponseHeaders(): Map<String, List<String>> = adopted?.responseHeaders ?: delegate.responseHeaders

    override fun close() {
        val head = adopted
        if (head != null) {
            val spec = adoptedSpec
            adopted = null
            adoptedSpec = null
            head.closeByAdopter()
            if (spec != null) listeners.forEach { it.onTransferEnd(this, spec, false) }
        } else if (usingDelegate) {
            usingDelegate = false
            delegate.close()
        }
    }
}
