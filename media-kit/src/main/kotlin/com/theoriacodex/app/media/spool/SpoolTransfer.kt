package com.theoriacodex.app.media.spool

import com.theoriacodex.app.diagnostics.NetworkUsage
import com.theoriacodex.app.media.admission.AdmissionReservation
import com.theoriacodex.app.media.checkedMediaLength
import com.theoriacodex.app.media.mediaRequest
import com.theoriacodex.app.media.withResponse
import com.theoriacodex.sources.http.RateLimitInterceptor.Companion.withoutRateLimitRecording
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.nanoseconds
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
    private val workers = HashMap<Long, Job>()
    private val watchdogs = ArrayList<Job>()
    private var resuming: Long? = null
    private lateinit var driver: CoroutineScope

    suspend fun run() {
        try {
            coroutineScope {
                driver = this
                var transferId = entry.state.value.transferId
                combine(entry.state, entry.connections) { _, _ -> }
                    .takeWhile { entry.state.value.outcome == null }
                    .collect {
                        val state = entry.state.value
                        if (state.transferId != transferId) {
                            drain(state)
                            entry.deleteStaleParts()
                            transferId = state.transferId
                        }
                        val dropped = cancelUnclaimed(state)
                        if (dropped.isNotEmpty()) watchdogs += driver.launch { abandon(dropped) }
                        workers.values.removeAll(Job::isCompleted)
                        watchdogs.removeAll(Job::isCompleted)
                        resumeAt(state.pausedUntil)
                        launchClaims(entry.connections.value)
                    }
                val remaining = coroutineContext.job.children.filterNot(watchdogs::contains).toList()
                remaining.forEach(Job::cancel)
                abandon(remaining)
            }
        } finally {
            reservation?.cancel()
            if (currentCoroutineContext().isActive) settle()
        }
    }

    private suspend fun drain(state: SpoolState) {
        cancelUnclaimed(state)
        abandon(unclaimed(state))
    }

    private suspend fun abandon(jobs: Collection<Job>) {
        if (withTimeoutOrNull(drainMs) { jobs.joinAll() } == null) entry.admission.releaseAbandoned()
    }

    private fun cancelUnclaimed(state: SpoolState): List<Job> = unclaimed(state).filter(Job::isActive).onEach(Job::cancel)

    private fun unclaimed(state: SpoolState): Collection<Job> = workers.filterKeys { id -> state.claims.none { it.id == id } }.values

    private fun resumeAt(pausedUntil: Long?) {
        if (pausedUntil == null || pausedUntil == resuming) return
        resuming = pausedUntil
        driver.launch {
            delay((pausedUntil - System.nanoTime()).nanoseconds)
            entry.update { it.resumed(pausedUntil) }
        }
    }

    private fun launchClaims(connections: Int) {
        while (true) {
            val (claimed, claim) = entry.step { if (driver.isActive) it.claimNext(connections) else it to null }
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
            entry.update { it.attemptFailed(claim.id, SpoolFailure.of(failure), System.nanoTime()) }
        } finally {
            entry.update { it.release(claim.id) }
        }
    }

    private suspend fun sequential(claim: SpoolClaim) = coroutineScope {
        val turns = TurnPacer(entry, reservation, this)
        try {
            turns.acquire()
            if (mayStart(claim)) stream(claim, turns)
        } finally {
            turns.close()
        }
    }

    private suspend fun stream(claim: SpoolClaim, turns: TurnPacer) {
        client.withResponse(request().build()) { response ->
            response.refusal()?.let { refusal ->
                val failure = SpoolFailure.Http(response.code, response.headers.toMultimap())
                val throttled = refusal == RangeAnswer.Throttled
                entry.update {
                    if (throttled && it.head == null && failure.outlastsPause) it.fail(claim.id, failure)
                    else it.attemptFailed(claim.id, failure, System.nanoTime(), throttled)
                }
                return@withResponse
            }
            val length = try {
                checkedMediaLength(response, Long.MAX_VALUE)
            } catch (failure: IOException) {
                return@withResponse end(claim, SpoolFailure.of(failure))
            }
            val head = SpoolHead(length.takeIf { it >= 0 }, response.headValidator(), response.acceptsRanges(), response.multiplexed(), response.origin())
            val headed = advance { it.head(claim.id, head) }
            settle()
            if (headed.claims.any { it.id == claim.id }) pump(response.body.byteStream(), claim, turns)
        }
    }

    private suspend fun range(claim: SpoolClaim, head: SpoolHead) = entry.withTurn(reservation) {
        if (!mayStart(claim)) return@withTurn
        val validator = checkNotNull(head.validator)
        val end = checkNotNull(claim.end)
        val request = request()
            .header("Range", "bytes=${claim.start}-${end - 1}")
            .header("If-Range", validator)
            .withoutRateLimitRecording()
            .build()
        client.withResponse(request) { response ->
            when (response.rangeAnswer(claim.start, end, head)) {
                RangeAnswer.Partial -> pump(response.body.byteStream(), claim)
                RangeAnswer.Ignored -> entry.update { it.refuseRanges(claim.id) }
                RangeAnswer.Untrusted -> entry.update { it.fallBack(claim.id) }
                RangeAnswer.Throttled -> entry.update { it.rangeThrottled(claim.id, System.nanoTime()) }
                RangeAnswer.Unavailable -> entry.update { it.rangeRefused(claim.id) }
            }
        }
    }

    private fun mayStart(claim: SpoolClaim): Boolean =
        entry.state.value.let { state -> state.pausedUntil == null && state.claims.any { it.id == claim.id } }

    private suspend fun pump(input: InputStream, claim: SpoolClaim, turns: TurnPacer? = null) = PartWriter(entry).use { writer ->
        val buffer = ByteArray(BUFFER_BYTES)
        var sinceChunk = 0L
        var wrote = false
        while (true) {
            currentCoroutineContext().ensureActive()
            sinceChunk = chunkBoundary(sinceChunk, turns)
            val started = System.nanoTime()
            val read = readBody(input, buffer, claim, started)
            val waited = System.nanoTime() - started
            if (read < 0) return@use endBody(claim, waited, wrote)
            sinceChunk += read
            val written = offer(claim, buffer, read, writer, waited) ?: return@use
            wrote = wrote || written > 0
        }
    }

    private fun readBody(input: InputStream, buffer: ByteArray, claim: SpoolClaim, started: Long): Int = try {
        input.read(buffer)
    } catch (failure: IOException) {
        givenUp(claim, System.nanoTime() - started)
        throw failure
    }

    private fun endBody(claim: SpoolClaim, waitedNs: Long, wrote: Boolean) {
        if (!endsTransfer(claim)) {
            if (givenUp(claim, waitedNs)) return
            if (!wrote) throw IOException("The media host ended the response without a byte the file lacked")
        }
        advance { it.endOfStream(claim.id, System.nanoTime()) }
    }

    private fun givenUp(claim: SpoolClaim, waitedNs: Long, replayed: Int = 0): Boolean =
        entry.update { it.waited(claim.id, waitedNs, replayed) }.outcome == SpoolOutcome.Failed

    private suspend fun chunkBoundary(sinceChunk: Long, turns: TurnPacer?): Long {
        if (sinceChunk < entry.state.value.policy.maxChunk) return sinceChunk
        turns?.next()
        if (entry.state.value.totalLength == null) settle()
        return 0
    }

    private fun endsTransfer(claim: SpoolClaim): Boolean {
        val state = entry.state.value
        val ended = state.endOfStream(claim.id, System.nanoTime())
        return ended.outcome != null || ended.transferId != state.transferId
    }

    private fun offer(claim: SpoolClaim, buffer: ByteArray, read: Int, writer: PartWriter, waitedNs: Long): Long? {
        var consumed = 0
        var written = 0L
        var uncharged = waitedNs
        while (consumed < read) {
            val (state, grant) = entry.step { it.grant(claim.id, read - consumed) }
            consumed += when (grant) {
                is SpoolGrant.Write -> {
                    if (!writer.write(state.transferId, claim.id, grant.offset, buffer, consumed, grant.bytes)) return null
                    advance { it.commit(claim.id, uncharged) }
                    uncharged = 0L
                    written += grant.bytes
                    grant.bytes
                }
                is SpoolGrant.Skip -> grant.bytes
                SpoolGrant.Stop -> break
            }
        }
        val ended = if (written == 0L) givenUp(claim, uncharged, replayed = consumed) else entry.state.value.outcome == SpoolOutcome.Failed
        return written.takeUnless { ended || consumed < read }
    }

    private fun request() = try {
        mediaRequest(entry.request.url, entry.request.headers)
    } catch (invalid: IllegalArgumentException) {
        throw IOException(invalid)
    }.newBuilder()
        .tag(NetworkUsage.Stack::class.java, entry.request.usage)
        .apply { if (!entry.request.recordsRateLimits) withoutRateLimitRecording() }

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

    fun write(transferId: Long, claimId: Long, offset: Long, buffer: ByteArray, from: Int, count: Int): Boolean = entry.ifGranted(transferId, claimId) {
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

private class TurnPacer(entry: SpoolEntry, reservation: AdmissionReservation?, scope: CoroutineScope) {
    private val granted = Channel<Unit>()
    private val finished = Channel<Unit>(capacity = 1)
    private val holder = scope.launch {
        while (true) {
            entry.withTurn(reservation) {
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

internal fun Response.rangeAnswer(start: Long, end: Long, head: SpoolHead): RangeAnswer = refusal() ?: when {
    (code == HTTP_PARTIAL_CONTENT || code == HTTP_OK) && origin() != head.origin -> RangeAnswer.Ignored
    code == HTTP_PARTIAL_CONTENT -> {
        val exact = header("Content-Range")?.trim() == "bytes $start-${end - 1}/${head.length}" &&
            body.contentLength() == end - start &&
            validator() == head.validator
        if (exact) RangeAnswer.Partial else RangeAnswer.Untrusted
    }
    code == HTTP_OK -> if (validator() == head.validator) RangeAnswer.Ignored else RangeAnswer.Untrusted
    else -> RangeAnswer.Untrusted
}

internal fun Response.refusal(): RangeAnswer? = when {
    code == HTTP_TOO_MANY_REQUESTS -> RangeAnswer.Throttled
    code >= HTTP_SERVER_ERROR -> RangeAnswer.Unavailable
    else -> null
}

internal fun Response.validator(): String? = strongETag() ?: header("Last-Modified")?.takeUnless(String::isBlank)

internal fun Response.headValidator(): String? = strongETag() ?: header("Last-Modified")?.takeIf { strongDate() }

internal fun Response.origin(): String =
    request.url.let { url -> "${url.scheme}://${url.host}:${url.port}${url.encodedPath}" + url.encodedQuery?.let { "?$it" }.orEmpty() }

private fun Response.strongETag(): String? = header("ETag")?.takeUnless { it.isBlank() || it.startsWith("W/") }

private fun Response.strongDate(): Boolean {
    val modified = headers.getDate("Last-Modified") ?: return false
    val sent = headers.getDate("Date") ?: return false
    return sent.time - modified.time >= STRONG_DATE_MS
}

private fun Response.acceptsRanges(): Boolean = header("Accept-Ranges")?.trim()?.equals("bytes", ignoreCase = true) == true

private fun Response.multiplexed(): Boolean = protocol != Protocol.HTTP_1_1 && protocol != Protocol.HTTP_1_0

private const val HTTP_OK = 200
private const val HTTP_PARTIAL_CONTENT = 206
private const val HTTP_TOO_MANY_REQUESTS = 429
private const val HTTP_SERVER_ERROR = 500
private const val STRONG_DATE_MS = 60_000L
