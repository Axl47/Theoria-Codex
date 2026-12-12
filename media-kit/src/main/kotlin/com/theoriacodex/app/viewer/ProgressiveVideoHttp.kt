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
import com.theoriacodex.app.diagnostics.MediaProtocol
import com.theoriacodex.app.diagnostics.MediaTransport
import com.theoriacodex.app.media.strongValidator
import java.io.EOFException
import java.io.IOException
import java.net.HttpURLConnection.HTTP_OK
import java.net.HttpURLConnection.HTTP_PARTIAL
import okhttp3.Call
import okhttp3.Headers
import okhttp3.Headers.Companion.toHeaders
import okhttp3.Request
import okhttp3.Response

internal const val UNKNOWN_SIZE = C.LENGTH_UNSET.toLong()
private const val RANGE_UNSATISFIABLE = 416
private val partialRange = Regex("""bytes (\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)
private val unsatisfiedRange = Regex("""bytes +\*/(\d+)""", RegexOption.IGNORE_CASE)

internal class VideoChangedException : IOException("Video changed during playback")
internal object WholeVideo

internal data class VideoRange(
    val length: Long,
    val total: Long,
    val validator: String?,
    val partial: Boolean,
) {
    val reusable: Boolean get() = validator != null || total != UNKNOWN_SIZE
}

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
        if (spec.position == 0L || total != null && total != spec.position) throw InvalidVideoRange()
        return VideoRange(0L, total ?: UNKNOWN_SIZE, null, partial = false)
    }
    val tag = headers.strongValidator()
    val size = headers.videoBodySize()
    if (status == HTTP_OK) {
        if (headers["Content-Range"] != null || (size != UNKNOWN_SIZE && size < spec.position)) throw InvalidVideoRange()
        return VideoRange(size, size, tag, partial = false)
    }
    if (status != HTTP_PARTIAL || contentRange == null) throw InvalidVideoRange()
    return partialVideoRange(spec, contentRange, size, tag)
}

private fun partialVideoRange(spec: DataSpec, contentRange: String, size: Long, tag: String?): VideoRange {
    val (first, last, document) = partialRange.matchEntire(contentRange)?.destructured ?: throw InvalidVideoRange()
    val start = first.byteCount()
    val end = last.byteCount()
    val total = if (document == "*") UNKNOWN_SIZE else document.byteCount()
    val length = end - start + 1
    if (start != spec.position || end < start || end == Long.MAX_VALUE || (total != UNKNOWN_SIZE && end >= total) ||
        (spec.length != UNKNOWN_SIZE && length > spec.length) || (size != UNKNOWN_SIZE && size != length)
    ) throw InvalidVideoRange()
    return VideoRange(length, total, tag, partial = true)
}

internal class ProgressiveVideoHttp(
    private val client: Call.Factory,
    private val speculative: Boolean = false,
    private val attachHead: ((Call) -> Boolean)? = null,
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
        try {
            connect(dataSpec, useRange = dataSpec.customData !== WholeVideo)
        } catch (error: InvalidVideoRange) {
            if (speculative || responseStatus != HTTP_PARTIAL || dataSpec.length == UNKNOWN_SIZE || dataSpec.customData === WholeVideo) throw error
            close()
            connect(dataSpec, useRange = false)
        }
        skip = if (responseStatus == HTTP_OK) dataSpec.position else 0L
        remaining = if (range.length == UNKNOWN_SIZE) UNKNOWN_SIZE else range.length - skip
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
            .header("Icy-MetaData", "1")
            .header("Accept-Encoding", "identity")
            .removeHeader("Range")
            .tag(HttpTransport::class.java, transport)
            .apply {
                val rangeHeader = HttpUtil.buildRangeRequestHeader(spec.position, spec.length)
                if (useRange && rangeHeader != null) header("Range", rangeHeader) else removeHeader("If-Range")
                if (attachHead != null) tag(EarlyHeadCallTag::class.java, EarlyHeadCallTag)
            }
            .build()
        val active = client.newCall(request)
        call = active
        if (attachHead?.invoke(active) == false) throw IOException("Head cancelled")
        val answer = active.execute()
        response = answer
        if (!answer.isSuccessful && answer.code != RANGE_UNSATISFIABLE) {
            throw HttpDataSource.InvalidResponseCodeException(
                answer.code, answer.message, null, answer.headers.toMultimap(), spec, ByteArray(0),
            )
        }
        range = videoRange(spec, answer.code, answer.headers)
        if (speculative && (!range.reusable || (answer.code == HTTP_OK && (spec.position > 0 || range.length !in 1..spec.length)))) {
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
