@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.net.Uri
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpUtil
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import com.theoriacodex.app.diagnostics.MediaProtocol
import com.theoriacodex.app.diagnostics.MediaTransport
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.Headers.Companion.toHeaders
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

const val FIRST_SCREEN_PREFETCH_CARDS = 6
internal const val FIRST_SCREEN_HEAD_BYTES = FEED_VIDEO_PREFETCH_BYTES

internal class EarlyVideoHeads(
    private val client: OkHttpClient,
    private val cache: Cache,
    private val scope: CoroutineScope,
    private val allowSpeculative: () -> Boolean,
    private val meteredChanges: Flow<Boolean>,
    private val onPrefetched: (cacheKey: String) -> Unit,
    private val onHeadCached: suspend (request: VideoPlaybackRequest, cacheKey: String) -> Unit,
    private val warm: suspend (VideoPlaybackRequest) -> Unit,
) {
    private val inFlight = ConcurrentHashMap<String, InFlightVideoHead>()
    private val speculativeJobs = ConcurrentHashMap.newKeySet<Job>()
    private val cancelGeneration = AtomicLong(0L)
    private val observerLock = Any()
    private var meteredObserver: Job? = null

    fun start(
        requests: List<VideoPlaybackRequest>,
        maxBytes: Long = FIRST_SCREEN_HEAD_BYTES,
    ) {
        if (requests.isEmpty() || !allowSpeculative()) return
        val generation = cancelGeneration.get()
        val selected = selectDistinctRequests(requests)
        if (selected.isEmpty()) return
        ensureObservingMetered()
        selected.forEach { request -> startOne(request, maxBytes, generation) }
        stopMeteredObserverIfIdle()
    }

    private fun selectDistinctRequests(requests: List<VideoPlaybackRequest>): List<VideoPlaybackRequest> {
        val seen = HashSet<String>()
        return requests.filter { request ->
            isHttpVideoLocation(request.location) && seen.add(requestIdentity(request))
        }.take(FIRST_SCREEN_PREFETCH_CARDS)
    }

    private fun requestIdentity(request: VideoPlaybackRequest): String =
        if (request.usesSharedCache()) videoCacheKey(request.location, request.headers) else request.location

    private fun startOne(request: VideoPlaybackRequest, maxBytes: Long, generation: Long) {
        if (!request.usesSharedCache()) {
            launchSpeculative(generation) { warm(request) }
            return
        }
        val key = videoCacheKey(request.location, request.headers)
        if (inFlight.containsKey(key)) return
        val head = InFlightVideoHead(key, request, maxBytes)
        if (inFlight.putIfAbsent(key, head) != null) return
        val job = scope.launch(start = CoroutineStart.LAZY) { runHead(key, head, request, maxBytes, generation) }
        head.job = job
        if (cancelGeneration.get() != generation || !allowSpeculative()) {
            head.cancelIfUnadopted()
            inFlight.remove(key, head)
            return
        }
        job.start()
    }

    private suspend fun runHead(
        key: String,
        head: InFlightVideoHead,
        request: VideoPlaybackRequest,
        maxBytes: Long,
        generation: Long,
    ) {
        var committed = false
        try {
            if (cancelGeneration.get() != generation || !allowSpeculative() || alreadyCached(key, maxBytes)) {
                head.markSkipped()
                return
            }
            committed = head.fetchAndCommit(client, cache, onPrefetched)
        } finally {
            head.finishIfUnadopted()
            inFlight.remove(key, head)
            stopMeteredObserverIfIdle()
        }
        if (committed && cancelGeneration.get() == generation && allowSpeculative()) {
            launchSpeculative(generation) { onHeadCached(request, key) }
        }
    }

    private fun launchSpeculative(generation: Long, block: suspend () -> Unit) {
        lateinit var job: Job
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (cancelGeneration.get() == generation && allowSpeculative()) {
                    runCatchingPreservingCancellation { block() }
                }
            } finally {
                speculativeJobs.remove(job)
                stopMeteredObserverIfIdle()
            }
        }
        speculativeJobs += job
        ensureObservingMetered()
        if (cancelGeneration.get() != generation || !allowSpeculative()) {
            speculativeJobs.remove(job)
            job.cancel()
            stopMeteredObserverIfIdle()
            return
        }
        job.start()
    }

    fun tryAdopt(cacheKey: String): InFlightVideoHead? {
        val head = inFlight[cacheKey] ?: return null
        return if (head.tryAdopt()) head else null
    }

    fun committingJob(cacheKey: String): Job? = inFlight[cacheKey]?.committingJob()

    fun isAdopted(cacheKey: String): Boolean = inFlight[cacheKey]?.isAdopted == true

    fun activeSpeculativeCount(): Int = inFlight.size + speculativeJobs.size

    fun cancelAll() {
        cancelGeneration.incrementAndGet()
        inFlight.values.forEach(InFlightVideoHead::cancelIfUnadopted)
        speculativeJobs.forEach(Job::cancel)
        stopMeteredObserverIfIdle()
    }

    private fun alreadyCached(key: String, maxBytes: Long): Boolean =
        cache.isFullyCached(key) || cache.getCachedLength(key, 0L, maxBytes) > 0L

    private fun ensureObservingMetered() {
        synchronized(observerLock) {
            if (meteredObserver?.isActive == true) return
            meteredObserver = scope.launch {
                meteredChanges.collect { metered -> if (metered) cancelAll() }
            }
        }
    }

    private fun stopMeteredObserverIfIdle() {
        synchronized(observerLock) {
            if (inFlight.isEmpty() && speculativeJobs.isEmpty()) {
                meteredObserver?.cancel()
                meteredObserver = null
            }
        }
    }
}

internal class InFlightVideoHead(
    val cacheKey: String,
    val request: VideoPlaybackRequest,
    private val maxBytes: Long,
) {
    private enum class State { UNADOPTED, ADOPTED, COMMITTING, DONE }

    private class ByteChunk(val data: ByteArray, var length: Int = 0)

    private val lock = ReentrantLock()
    private val updated = lock.newCondition()
    private val commitDone = CompletableDeferred<Unit>()
    private var state = State.UNADOPTED
    private var headersReady = false
    private var adoptRejected = false
    private var eof = false
    private var failure: IOException? = null
    private var closedByAdopter = false
    private var cancelledUnadopted = false
    private var status = 0
    private var headers: Map<String, List<String>> = emptyMap()
    private var finalUri: Uri? = null
    private var contentLength = C.LENGTH_UNSET.toLong()
    private var documentLength = C.LENGTH_UNSET.toLong()
    private var transport: HttpTransport? = null
    private val chunks = ArrayList<ByteChunk>()
    private var totalWritten = 0L

    @Volatile var job: Job? = null
    @Volatile private var call: Call? = null

    val mediaProtocol: MediaProtocol? get() = transport?.protocol
    val openedConnection: Boolean get() = transport?.openedConnection != false
    val responseStatus: Int? get() = status.takeIf { it > 0 }
    val responseContentType: String? get() = headers.headerValue("Content-Type")
    val responseHeaders: Map<String, List<String>> get() = headers
    val uri: Uri? get() = finalUri
    val length: Long get() = contentLength
    val totalLength: Long get() = documentLength
    val isAdopted: Boolean get() = lock.withLock { state == State.ADOPTED }

    fun tryAdopt(): Boolean = lock.withLock {
        if (state != State.UNADOPTED || adoptRejected) return false
        state = State.ADOPTED
        true
    }

    fun committingJob(): Job? = lock.withLock {
        commitDone.takeIf { state == State.COMMITTING }
    }

    fun markSkipped() {
        lock.withLock {
            if (state == State.UNADOPTED) state = State.DONE
            updated.signalAll()
        }
        commitDone.complete(Unit)
    }

    fun finishIfUnadopted() {
        lock.withLock {
            if (state == State.UNADOPTED || state == State.COMMITTING) {
                state = State.DONE
                chunks.clear()
            }
            eof = true
            updated.signalAll()
        }
        commitDone.complete(Unit)
    }

    fun cancelIfUnadopted() {
        val toCancel = lock.withLock {
            if (state != State.UNADOPTED) return
            state = State.DONE
            cancelledUnadopted = true
            eof = true
            chunks.clear()
            updated.signalAll()
            call
        }
        commitDone.complete(Unit)
        toCancel?.cancel()
        job?.cancel()
    }

    fun closeByAdopter() {
        val toCancel = lock.withLock {
            closedByAdopter = true
            chunks.clear()
            updated.signalAll()
            if (eof) null else call
        }
        toCancel?.cancel()
    }

    @Throws(IOException::class)
    fun awaitHeaders(): Boolean {
        lock.withLock {
            while (!headersReady && !adoptRejected && failure == null && !eof && !closedByAdopter) {
                try {
                    updated.await()
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    closeByAdopter()
                    throw InterruptedIOException()
                }
            }
            return headersReady && !adoptRejected && !closedByAdopter
        }
    }

    @Throws(IOException::class)
    fun readAt(cursor: Cursor, buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        lock.withLock {
            while (cursor.position >= totalWritten && !eof && failure == null && !closedByAdopter) {
                try {
                    updated.await()
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    closeByAdopter()
                    throw InterruptedIOException()
                }
            }
            if (cursor.position < totalWritten) return copyBuffered(cursor, buffer, offset, length)
            failure?.let { throw it }
            return C.RESULT_END_OF_INPUT
        }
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

    fun fetchAndCommit(
        client: OkHttpClient,
        cache: Cache,
        onPrefetched: (cacheKey: String) -> Unit,
    ): Boolean {
        val observed = HttpTransport()
        val activeCall = client.newCall(buildHeadRequest(observed))
        if (!attachCall(activeCall)) {
            activeCall.cancel()
            return false
        }
        val shouldCommit = executeHeadCall(activeCall, observed)
        return if (shouldCommit) commitToCache(cache, onPrefetched) else false
    }

    private fun buildHeadRequest(observed: HttpTransport): Request = Request.Builder()
        .url(request.location)
        .headers(request.headers.toHeaders())
        .header("Range", "bytes=0-${maxBytes - 1}")
        .tag(HttpTransport::class.java, observed)
        .build()

    private fun attachCall(activeCall: Call): Boolean = lock.withLock {
        call = activeCall
        !cancelledUnadopted && !closedByAdopter
    }

    private fun executeHeadCall(activeCall: Call, observed: HttpTransport): Boolean = try {
        val completed = activeCall.execute().use { response -> readResponse(response, activeCall, observed) }
        if (completed) transitionAfterDownload() else false
    } catch (error: Throwable) {
        activeCall.cancel()
        recordFailure(error)
        false
    }

    private fun readResponse(response: Response, activeCall: Call, observed: HttpTransport): Boolean {
        if (!response.isSuccessful || response.code == HTTP_RANGE_NOT_SATISFIABLE) {
            throw IOException("Unexpected early head status ${response.code}")
        }
        val isFullResponse = response.code == HTTP_OK
        val bodyLength = response.body.contentLength()
        if (registerHeaders(response, observed, isFullResponse, bodyLength)) {
            activeCall.cancel()
            return false
        }
        return drainBody(response.body.byteStream(), activeCall, isFullResponse, bodyLength)
    }

    private fun registerHeaders(
        response: Response,
        observed: HttpTransport,
        isFullResponse: Boolean,
        bodyLength: Long,
    ): Boolean {
        val docLength = resolveDocumentLength(response, isFullResponse, bodyLength)
        val unadoptable = isUnadoptable(isFullResponse, bodyLength, docLength)
        val cappedLength = if (bodyLength >= 0L) minOf(bodyLength, maxBytes) else C.LENGTH_UNSET.toLong()
        return lock.withLock {
            status = response.code
            headers = response.headers.toMultimap()
            finalUri = response.request.url.toString().toUri()
            contentLength = cappedLength
            documentLength = docLength
            transport = observed
            if (unadoptable) adoptRejected = true else headersReady = true
            updated.signalAll()
            unadoptable && state == State.ADOPTED
        }
    }

    private fun isUnadoptable(isFullResponse: Boolean, bodyLength: Long, docLength: Long): Boolean =
        (isFullResponse && (bodyLength < 0L || bodyLength > maxBytes)) ||
            (!isFullResponse && docLength == C.LENGTH_UNSET.toLong())

    private fun resolveDocumentLength(response: Response, isFullResponse: Boolean, bodyLength: Long): Long =
        if (isFullResponse) {
            bodyLength.takeIf { it >= 0L } ?: C.LENGTH_UNSET.toLong()
        } else {
            HttpUtil.getDocumentSize(response.header("Content-Range"))
        }

    private fun drainBody(
        stream: InputStream,
        activeCall: Call,
        isFullResponse: Boolean,
        bodyLength: Long,
    ): Boolean {
        val scratch = ByteArray(CHUNK_READ_BYTES)
        var remaining = maxBytes
        while (remaining > 0L) {
            if (isStopped()) {
                activeCall.cancel()
                return false
            }
            val want = minOf(scratch.size.toLong(), remaining).toInt()
            val read = stream.read(scratch, 0, want)
            if (read < 0) break
            if (read > 0) {
                if (!appendBytes(scratch, read)) {
                    activeCall.cancel()
                    return false
                }
                remaining -= read
            }
        }
        if (remaining == 0L && hasUnreadTail(stream, isFullResponse, bodyLength)) activeCall.cancel()
        return true
    }

    private fun isStopped(): Boolean = lock.withLock { cancelledUnadopted || closedByAdopter }

    private fun appendBytes(source: ByteArray, count: Int): Boolean = lock.withLock {
        if (cancelledUnadopted || closedByAdopter) return false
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

    private fun hasUnreadTail(stream: InputStream, isFullResponse: Boolean, bodyLength: Long): Boolean =
        (isFullResponse && bodyLength != maxBytes) || stream.read() != -1

    private fun transitionAfterDownload(): Boolean = lock.withLock {
        eof = true
        val commit = state == State.UNADOPTED && totalWritten > 0L
        if (commit) {
            state = State.COMMITTING
        } else if (state == State.UNADOPTED) {
            state = State.DONE
            chunks.clear()
        }
        updated.signalAll()
        commit
    }

    private fun recordFailure(error: Throwable) {
        val io = (error as? IOException) ?: IOException(error)
        lock.withLock {
            failure = io
            eof = true
            if (state == State.UNADOPTED) {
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
        val upstream = DataSource.Factory { MemoryHeadDataSource(snapshot, commitHeaders, commitUri, total) }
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
        var committed = false
        try {
            try {
                source.open(spec)
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (source.read(buffer, 0, buffer.size) != C.RESULT_END_OF_INPUT) {
                    continue
                }
            } finally {
                source.close()
            }
            onPrefetched(cacheKey)
            committed = true
        } catch (_: RangeHeldByAnotherWriter) {
            committed = false
        } catch (_: IOException) {
            committed = false
        } finally {
            lock.withLock {
                state = State.DONE
                chunks.clear()
                updated.signalAll()
            }
            commitDone.complete(Unit)
        }
        return committed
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
    ) : DataSource {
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
        const val CHUNK_READ_BYTES = 16 * 1024
        const val HTTP_OK = 200
        const val HTTP_RANGE_NOT_SATISFIABLE = 416
    }
}

internal class AdoptingHttpDataSourceFactory(
    private val earlyHeads: EarlyVideoHeads,
    private val delegate: DataSource.Factory,
) : DataSource.Factory {
    override fun createDataSource(): DataSource = AdoptingHttpDataSource(earlyHeads, delegate.createDataSource())
}

private class AdoptingHttpDataSource(
    private val earlyHeads: EarlyVideoHeads,
    private val delegate: DataSource,
) : DataSource, MediaTransport {
    private val listeners = ArrayList<TransferListener>()
    private var adopted: InFlightVideoHead? = null
    private var adoptedSpec: DataSpec? = null
    private var cursor = InFlightVideoHead.Cursor()
    private var adoptedLimit = Long.MAX_VALUE
    private var adoptedRead = 0L
    private var usingDelegate = false

    override val mediaProtocol: MediaProtocol?
        get() = adopted?.mediaProtocol ?: (delegate as? MediaTransport)?.mediaProtocol

    override val openedConnection: Boolean
        get() = adopted?.openedConnection ?: (delegate as? MediaTransport)?.openedConnection != false

    override val joinedInFlight: Boolean
        get() = adopted != null

    override val responseStatus: Int?
        get() = adopted?.responseStatus ?: (delegate as? MediaTransport)?.responseStatus

    override val responseContentType: String?
        get() = adopted?.responseContentType ?: (delegate as? MediaTransport)?.responseContentType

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
        val key = dataSpec.key ?: return null
        if (dataSpec.position != 0L) return null
        val candidate = earlyHeads.tryAdopt(key) ?: return null
        if (candidate.awaitHeaders()) return candidate
        candidate.closeByAdopter()
        return null
    }

    private fun openAdopted(candidate: InFlightVideoHead, dataSpec: DataSpec): Long {
        adopted = candidate
        adoptedSpec = dataSpec
        cursor = InFlightVideoHead.Cursor()
        adoptedRead = 0L
        adoptedLimit = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else Long.MAX_VALUE
        usingDelegate = false
        listeners.forEach { it.onTransferInitializing(this, dataSpec, true) }
        listeners.forEach { it.onTransferStart(this, dataSpec, true) }
        val total = candidate.totalLength
        return when {
            total >= 0L && dataSpec.length != C.LENGTH_UNSET.toLong() -> minOf(total, dataSpec.length)
            total >= 0L -> total
            else -> C.LENGTH_UNSET.toLong()
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val head = adopted ?: return delegate.read(buffer, offset, length)
        if (length == 0) return 0
        val remaining = adoptedLimit - adoptedRead
        if (remaining <= 0L) return C.RESULT_END_OF_INPUT
        val want = minOf(length.toLong(), remaining).toInt()
        val read = head.readAt(cursor, buffer, offset, want)
        if (read > 0) {
            adoptedRead += read
            adoptedSpec?.let { spec -> listeners.forEach { it.onBytesTransferred(this, spec, true, read) } }
            return read
        }
        return continuePastHead(head, buffer, offset, length)
    }

    private fun continuePastHead(head: InFlightVideoHead, buffer: ByteArray, offset: Int, length: Int): Int {
        val spec = adoptedSpec ?: return C.RESULT_END_OF_INPUT
        val total = head.totalLength
        val reachedDocumentEnd = total >= 0L && adoptedRead >= total
        val reachedSpecEnd = adoptedRead >= adoptedLimit
        if (reachedDocumentEnd || reachedSpecEnd) return C.RESULT_END_OF_INPUT
        adopted = null
        adoptedSpec = null
        head.closeByAdopter()
        listeners.forEach { it.onTransferEnd(this, spec, true) }
        usingDelegate = true
        delegate.open(spec.subrange(adoptedRead))
        return delegate.read(buffer, offset, length)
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
            if (spec != null) listeners.forEach { it.onTransferEnd(this, spec, true) }
        } else if (usingDelegate) {
            usingDelegate = false
            delegate.close()
        }
    }
}

private fun Map<String, List<String>>.headerValue(name: String): String? =
    entries.firstOrNull { (header, _) -> header.equals(name, ignoreCase = true) }?.value?.firstOrNull()
