package com.theoriacodex.app.media.spool

import com.theoriacodex.app.diagnostics.NetworkUsage
import com.theoriacodex.app.media.MediaHttpException
import com.theoriacodex.app.media.admission.AdmissionReservation
import com.theoriacodex.app.media.checkedMediaLength
import com.theoriacodex.app.media.mediaRequest
import com.theoriacodex.app.media.withResponse
import com.theoriacodex.app.network.withoutRateLimitRecording
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response

internal class SpoolTransfer(
    private val entry: SpoolEntry,
    private val client: OkHttpClient,
    private val reservation: AdmissionReservation?,
    private val drainMs: Long,
    private val settle: () -> Unit,
) {
    private val throttled = MutableStateFlow(false)
    private val workers = HashMap<Long, Job>()
    private lateinit var driver: CoroutineScope

    suspend fun run() {
        try {
            coroutineScope {
                driver = this
                entry.backoff.remainingMs().takeIf { it > 0 }?.let { remaining -> pause { remaining } }
                var transferId = entry.state.value.transferId
                combine(entry.state, entry.connections, throttled) { _, _, _ -> }
                    .takeWhile { entry.state.value.outcome == null }
                    .collect {
                        val state = entry.state.value
                        if (state.transferId != transferId) {
                            drain(state)
                            entry.deleteStaleParts()
                            transferId = state.transferId
                        }
                        workers.values.removeAll(Job::isCompleted)
                        launchClaims(entry.connections.value)
                    }
                coroutineContext.cancelChildren()
            }
        } finally {
            reservation?.cancel()
            settle()
        }
    }

    private suspend fun drain(state: SpoolState) {
        val obsolete = workers.filterKeys { id -> state.claims.none { it.id == id } }.values
        obsolete.forEach(Job::cancel)
        withTimeoutOrNull(drainMs) { obsolete.joinAll() }
    }

    private fun launchClaims(connections: Int) {
        while (!throttled.value) {
            val (claimed, claim) = entry.step { it.claimNext(connections) }
            if (claim == null) return
            val head = claimed.head
            workers[claim.id] = driver.launch(start = CoroutineStart.ATOMIC) { work(claim, head) }
        }
    }

    private suspend fun work(claim: SpoolClaim, head: SpoolHead?) {
        try {
            if (claim.sequential) sequential(claim) else range(claim, checkNotNull(head))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: IOException) {
            entry.update { it.attemptFailed(claim.id, SpoolFailure.of(failure)) }
        } finally {
            entry.update { it.release(claim.id) }
        }
    }

    private suspend fun sequential(claim: SpoolClaim) = coroutineScope {
        val turns = TurnPacer(entry, this)
        try {
            turns.acquire()
            if (!throttled.value) stream(claim, turns)
        } finally {
            turns.close()
        }
    }

    private suspend fun stream(claim: SpoolClaim, turns: TurnPacer) {
        client.withResponse(request().build()) { response ->
            val length = try {
                checkedMediaLength(response, Long.MAX_VALUE)
            } catch (failure: IOException) {
                return@withResponse end(claim, SpoolFailure.of(failure))
            }
            val head = SpoolHead(length.takeIf { it >= 0 }, response.validator(), response.acceptsRanges(), response.multiplexed())
            val headed = advance { it.head(claim.id, head) }
            settle()
            if (headed.claims.any { it.id == claim.id }) pump(response.body.byteStream(), claim, turns)
        }
    }

    private suspend fun range(claim: SpoolClaim, head: SpoolHead) = entry.withTurn {
        if (throttled.value) return@withTurn
        val validator = checkNotNull(head.validator)
        val end = checkNotNull(claim.end)
        val request = request()
            .header("Range", "bytes=${claim.start}-${end - 1}")
            .header("If-Range", validator)
            .withoutRateLimitRecording()
            .build()
        client.withResponse(request) { response ->
            when (response.rangeAnswer(claim.start, end, head.length, validator)) {
                RangeAnswer.Partial -> {
                    entry.backoff.reset()
                    pump(response.body.byteStream(), claim)
                }
                RangeAnswer.Ignored -> entry.update { it.refuseRanges(claim.id) }
                RangeAnswer.Untrusted -> entry.update { it.fallBack(claim.id) }
                RangeAnswer.Throttled -> refusedOr(claim) { backOff() }
                RangeAnswer.Unavailable -> refusedOr(claim) { throw MediaHttpException(response.code) }
            }
        }
    }

    private fun backOff() = pause(entry.backoff::start)

    private inline fun refusedOr(claim: SpoolClaim, retry: () -> Unit) {
        if (entry.backoff.refused()) entry.update { it.refuseRanges(claim.id) } else retry()
    }

    private fun pause(waitMs: () -> Long) {
        if (!throttled.compareAndSet(expect = false, update = true)) return
        val wait = waitMs()
        driver.launch {
            delay(wait)
            throttled.value = false
        }
    }

    private suspend fun pump(input: InputStream, claim: SpoolClaim, turns: TurnPacer? = null) = PartWriter(entry).use { writer ->
        val buffer = ByteArray(BUFFER_BYTES)
        var sinceChunk = 0L
        var wrote = false
        while (true) {
            currentCoroutineContext().ensureActive()
            sinceChunk = chunkBoundary(sinceChunk, turns)
            val read = input.read(buffer)
            if (read < 0) {
                if (!wrote && !endsTransfer(claim)) throw IOException("The media host ended the response without a byte the file lacked")
                advance { it.endOfStream(claim.id) }
                return@use
            }
            sinceChunk += read
            val written = offer(claim, buffer, read, writer) ?: return@use
            wrote = wrote || written > 0
        }
    }

    private suspend fun chunkBoundary(sinceChunk: Long, turns: TurnPacer?): Long {
        if (sinceChunk < entry.state.value.policy.maxChunk) return sinceChunk
        turns?.next()
        if (entry.state.value.totalLength == null) settle()
        return 0
    }

    private fun endsTransfer(claim: SpoolClaim): Boolean {
        val state = entry.state.value
        val ended = state.endOfStream(claim.id)
        return ended.outcome != null || ended.transferId != state.transferId
    }

    private fun offer(claim: SpoolClaim, buffer: ByteArray, read: Int, writer: PartWriter): Long? {
        var consumed = 0
        var written = 0L
        while (consumed < read) {
            val (state, grant) = entry.step { it.grant(claim.id, read - consumed) }
            consumed += when (grant) {
                is SpoolGrant.Write -> {
                    if (!writer.write(state.transferId, grant.offset, buffer, consumed, grant.bytes)) return null
                    advance { it.commit(claim.id) }
                    written += grant.bytes
                    grant.bytes
                }
                is SpoolGrant.Skip -> grant.bytes
                SpoolGrant.Stop -> return null
            }
        }
        return written
    }

    private fun request() = try {
        mediaRequest(entry.request.url, entry.request.headers)
    } catch (invalid: IllegalArgumentException) {
        throw IOException(invalid)
    }.newBuilder()
        .tag(NetworkUsage.Stack::class.java, entry.request.usage)

    private fun end(claim: SpoolClaim, failure: SpoolFailure) {
        entry.update { it.fail(claim.id, failure) }
    }

    private inline fun advance(change: (SpoolState) -> SpoolState): SpoolState = entry.update(change).also { state ->
        if (state.outcome == SpoolOutcome.Complete) entry.finish(state)
    }

    private companion object {
        const val BUFFER_BYTES = 64 * 1024
    }
}

private class PartWriter(private val entry: SpoolEntry) : AutoCloseable {
    private var transferId: Long? = null
    private var channel: FileChannel? = null

    fun write(transferId: Long, offset: Long, buffer: ByteArray, from: Int, count: Int): Boolean = entry.ifLive(transferId) {
        val target = channel?.takeIf { this.transferId == transferId } ?: open(transferId)
        val bytes = ByteBuffer.wrap(buffer, from, count)
        while (bytes.hasRemaining()) target.write(bytes, offset + bytes.position() - from)
    } != null

    private fun open(transferId: Long): FileChannel {
        channel?.close()
        return FileChannel.open(entry.part(transferId).toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE).also {
            this.transferId = transferId
            channel = it
        }
    }

    override fun close() {
        channel?.close()
    }
}

internal class SpoolBackoff {
    private val nextMs = AtomicLong(FIRST_BACKOFF_MS)
    private val refusals = AtomicInteger()

    @Volatile
    private var untilNanos = System.nanoTime()

    fun start(): Long = nextMs.getAndUpdate { minOf(it * 2, MAX_BACKOFF_MS) }.also { wait ->
        untilNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(wait)
    }

    fun remainingMs(): Long = TimeUnit.NANOSECONDS.toMillis(untilNanos - System.nanoTime())

    fun refused(): Boolean = refusals.incrementAndGet() >= MAX_RANGE_REFUSALS

    fun reset() {
        nextMs.set(FIRST_BACKOFF_MS)
        refusals.set(0)
    }

    private companion object {
        const val FIRST_BACKOFF_MS = 2_000L
        const val MAX_BACKOFF_MS = 30_000L
        const val MAX_RANGE_REFUSALS = 2
    }
}

private class TurnPacer(entry: SpoolEntry, scope: CoroutineScope) {
    private val granted = Channel<Unit>()
    private val finished = Channel<Unit>(capacity = 1)
    private val holder = scope.launch {
        while (true) {
            entry.withTurn {
                granted.send(Unit)
                finished.receive()
            }
        }
    }

    suspend fun acquire() = granted.receive()

    suspend fun next() {
        finished.trySend(Unit)
        acquire()
    }

    fun close() = holder.cancel()
}

internal enum class RangeAnswer { Partial, Ignored, Untrusted, Throttled, Unavailable }

internal fun Response.rangeAnswer(start: Long, end: Long, length: Long?, validator: String): RangeAnswer = when {
    code == HTTP_PARTIAL_CONTENT -> {
        val exact = header("Content-Range")?.trim() == "bytes $start-${end - 1}/$length" &&
            body.contentLength() == end - start &&
            validator() == validator
        if (exact) RangeAnswer.Partial else RangeAnswer.Untrusted
    }
    code == HTTP_OK -> if (validator() == validator) RangeAnswer.Ignored else RangeAnswer.Untrusted
    code == HTTP_TOO_MANY_REQUESTS -> RangeAnswer.Throttled
    code >= HTTP_SERVER_ERROR -> RangeAnswer.Unavailable
    else -> RangeAnswer.Untrusted
}

internal fun Response.validator(): String? =
    header("ETag")?.takeUnless { it.isBlank() || it.startsWith("W/") } ?: header("Last-Modified")?.takeUnless(String::isBlank)

private fun Response.acceptsRanges(): Boolean = header("Accept-Ranges")?.trim()?.equals("bytes", ignoreCase = true) == true

private fun Response.multiplexed(): Boolean = protocol != Protocol.HTTP_1_1 && protocol != Protocol.HTTP_1_0

private const val HTTP_OK = 200
private const val HTTP_PARTIAL_CONTENT = 206
private const val HTTP_TOO_MANY_REQUESTS = 429
private const val HTTP_SERVER_ERROR = 500
