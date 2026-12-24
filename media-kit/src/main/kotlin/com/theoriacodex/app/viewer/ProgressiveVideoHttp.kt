@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.net.Uri
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.HttpUtil
import androidx.media3.datasource.TransferListener
import com.theoriacodex.app.diagnostics.MediaProtocol
import com.theoriacodex.app.diagnostics.MediaTransport
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection.HTTP_OK
import java.net.HttpURLConnection.HTTP_PARTIAL
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.Headers.Companion.toHeaders
import okhttp3.Request
import okhttp3.Response

internal const val UNKNOWN_SIZE = C.LENGTH_UNSET.toLong()
private const val RANGE_UNSATISFIABLE = 416
private val partialRange = Regex("""bytes (\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)
private val unsatisfiedRange = Regex("""bytes +\*/(\d+)""", RegexOption.IGNORE_CASE)

internal object OmitVideoRange
internal object MovieTail

internal data class VideoRange(val length: Long, val total: Long, val partial: Boolean)

internal interface VideoChunkSource : DataSource, MediaTransport {
    val range: VideoRange

    fun interface Factory : DataSource.Factory {
        override fun createDataSource(): VideoChunkSource
    }
}

internal class UnusableVideoHead : IOException("Cannot reuse speculative video bytes")

internal class InvalidVideoRange : IOException("Invalid video byte range")

private fun String.byteCount(): Long = takeIf { it.isNotEmpty() && it.all { char -> char in '0'..'9' } }?.toLongOrNull()
    ?: throw InvalidVideoRange()

private fun Headers.videoBodySize(): Long {
    if (values("Content-Encoding").any { !it.equals("identity", true) && !it.equals("none", true) }) throw InvalidVideoRange()
    val transfer = values("Transfer-Encoding")
    if (transfer.singleOrNull().equals("chunked", true)) return UNKNOWN_SIZE
    if (transfer.isNotEmpty()) throw InvalidVideoRange()
    val sizes = values("Content-Length").flatMap { it.split(',') }.map { it.trim().byteCount() }.distinct()
    if (sizes.size > 1) throw InvalidVideoRange()
    return sizes.singleOrNull() ?: UNKNOWN_SIZE
}

internal fun videoRange(spec: DataSpec, status: Int, headers: Headers): VideoRange {
    val contentRange = headers.values("Content-Range").singleOrNull()
    if (status == RANGE_UNSATISFIABLE) {
        val total = unsatisfiedRange.matchEntire(contentRange.orEmpty())?.groupValues?.get(1)?.byteCount()
        if (spec.position == 0L || total != null && total > spec.position) throw InvalidVideoRange()
        return VideoRange(0L, total ?: UNKNOWN_SIZE, partial = false)
    }
    val size = headers.videoBodySize()
    if (status == HTTP_OK) {
        if (headers["Content-Range"] != null) throw InvalidVideoRange()
        return VideoRange(size, size, partial = false)
    }
    if (status != HTTP_PARTIAL || contentRange == null) throw InvalidVideoRange()
    return partialVideoRange(spec, contentRange, size)
}

private fun partialVideoRange(spec: DataSpec, contentRange: String, size: Long): VideoRange {
    val (first, last, document) = partialRange.matchEntire(contentRange)?.destructured ?: throw InvalidVideoRange()
    val start = first.byteCount()
    val end = last.byteCount()
    val total = if (document == "*") UNKNOWN_SIZE else document.byteCount()
    val length = end - start + 1
    if (spec.customData === MovieTail && total != spec.position + spec.length) throw InvalidVideoRange()
    if (start != spec.position || end < start || end == Long.MAX_VALUE || (total != UNKNOWN_SIZE && end >= total) ||
        (spec.length != UNKNOWN_SIZE && length > spec.length) || (size != UNKNOWN_SIZE && size != length)
    ) throw InvalidVideoRange()
    return VideoRange(length, total, partial = true)
}

internal class OpenFallbackDataSource(
    private val cached: DataSource,
    private val uncached: DataSource.Factory,
) : DataSource {
    private val listeners = mutableListOf<TransferListener>()
    private var active = cached

    override fun addTransferListener(transferListener: TransferListener) {
        cached.addTransferListener(transferListener)
        listeners += transferListener
    }

    override fun open(dataSpec: DataSpec): Long {
        active = cached
        return try {
            cached.open(dataSpec)
        } catch (_: UncacheableWholeResponse) {
            cached.close()
            active = uncached.createDataSource()
            listeners.forEach(active::addTransferListener)
            active.open(dataSpec)
        }
    }

    override fun getUri(): Uri? = active.uri
    override fun getResponseHeaders(): Map<String, List<String>> = active.responseHeaders
    override fun read(buffer: ByteArray, offset: Int, length: Int) = active.read(buffer, offset, length)
    override fun close() = active.close()
}

private class UncacheableWholeResponse : IOException("Untrusted video response framing")

internal fun Request.Builder.progressiveHeaders(): Request.Builder =
    header("Icy-MetaData", "1").header("Accept-Encoding", "identity").removeHeader("Range")

private fun Call.awaitResponse(): Response {
    val answer = CompletableFuture<Response>()
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            answer.completeExceptionally(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (!answer.complete(response)) response.close()
        }
    })
    return try {
        answer.get()
    } catch (failure: ExecutionException) {
        throw failure.cause ?: failure
    } catch (_: InterruptedException) {
        cancel()
        if (!answer.completeExceptionally(InterruptedIOException())) answer.whenComplete { late, _ -> late?.close() }
        throw InterruptedIOException()
    }
}

internal class ProgressiveVideoHttp(
    private val client: Call.Factory,
    private val speculative: Boolean = false,
    private val transfer: VideoTransfers.Transfer? = null,
) : BaseDataSource(true), VideoChunkSource {
    @Volatile private var call: Call? = null
    private var transport = HttpTransport()
    private var response: Response? = null
    private var skip = 0L
    private var remaining = UNKNOWN_SIZE
    private var started = false
    override lateinit var range: VideoRange
        private set

    override val mediaProtocol: MediaProtocol? get() = transport.protocol
    override val openedConnection: Boolean get() = transport.openedConnection
    override val responseStatus: Int? get() = response?.code
    override val responseContentType: String? get() = response?.header("Content-Type")
    override fun getUri(): Uri? = response?.request?.url?.toString()?.toUri()
    override fun getResponseHeaders(): Map<String, List<String>> = response?.headers?.toMultimap().orEmpty()

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val requested = dataSpec.customData !== OmitVideoRange &&
            (dataSpec.position != 0L || dataSpec.length != UNKNOWN_SIZE)
        try {
            connect(dataSpec, useRange = requested)
        } catch (error: InvalidVideoRange) {
            if (speculative || !requested || responseStatus != HTTP_PARTIAL) throw error
            close()
            connect(dataSpec, useRange = false)
        }
        skip = if (responseStatus == HTTP_OK) dataSpec.position else 0L
        remaining = if (range.length == UNKNOWN_SIZE) UNKNOWN_SIZE else (range.length - skip).coerceAtLeast(0L)
        started = true
        transferStarted(dataSpec)
        if (dataSpec.length != UNKNOWN_SIZE && (remaining == UNKNOWN_SIZE || remaining > dataSpec.length)) remaining = dataSpec.length
        return remaining
    }

    private fun connect(spec: DataSpec, useRange: Boolean) {
        transport = HttpTransport()
        val request = Request.Builder()
            .url(spec.uri.toString())
            .headers(spec.httpRequestHeaders.toHeaders())
            .progressiveHeaders()
            .tag(HttpTransport::class.java, transport)
            .tag(VideoTransfers.Transfer::class.java, transfer)
            .standingDownFor(transfer)
            .apply {
                if (useRange) HttpUtil.buildRangeRequestHeader(spec.position, spec.length)?.let { header("Range", it) }
                if (transfer?.head != null && spec.key == null) tag(EarlyHeadCallTag::class.java, EarlyHeadCallTag)
            }
            .build()
        val active = client.newCall(request)
        call = active
        if (transfer?.attach(active) == false) throw IOException("Video transfer cancelled")
        val answer = active.awaitResponse()
        response = answer
        if (active.isCanceled()) throw IOException("Video transfer cancelled")
        if (!answer.isSuccessful && answer.code != RANGE_UNSATISFIABLE) {
            throw HttpDataSource.InvalidResponseCodeException(
                answer.code, answer.message, null, answer.headers.toMultimap(), spec, ByteArray(0),
            )
        }
        range = try {
            videoRange(spec, answer.code, answer.headers)
        } catch (invalid: InvalidVideoRange) {
            if (answer.code == HTTP_OK) throw UncacheableWholeResponse()
            throw invalid
        }
        if (speculative && answer.code == HTTP_OK && (spec.position > 0 || range.length !in 1..spec.length)) {
            throw UnusableVideoHead()
        }
    }

    private fun skipPrefix() {
        val scratch = ByteArray(DEFAULT_BUFFER_SIZE)
        while (skip > 0L) {
            val count = checkNotNull(response).body.byteStream().read(scratch, 0, minOf(skip, scratch.size.toLong()).toInt())
            if (count < 0) throw EOFException()
            bytesTransferred(count)
            skip -= count
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        if (skip > 0) skipPrefix()
        val body = checkNotNull(response).body
        val want = if (remaining == UNKNOWN_SIZE) length else minOf(length.toLong(), remaining).toInt()
        val count = body.byteStream().read(buffer, offset, want)
        if (transfer?.job?.isActive == false) throw IOException("Video transfer cancelled")
        if (count < 0) {
            if (remaining > 0 && range.length != UNKNOWN_SIZE) throw EOFException("Incomplete video response")
            return C.RESULT_END_OF_INPUT
        }
        if (remaining != UNKNOWN_SIZE) remaining -= count
        if (remaining == 0L && range.partial && response?.header("Transfer-Encoding") != null && body.byteStream().read() != -1) {
            throw InvalidVideoRange()
        }
        bytesTransferred(count)
        return count
    }

    fun cancelActiveCall() {
        call?.cancel()
    }

    override fun close() {
        cancelActiveCall()
        call = null
        response?.close()
        response = null
        if (started) {
            started = false
            transferEnded()
        }
    }
}
