package com.theoriacodex.app.media.spool

import com.theoriacodex.app.network.recordingRateLimits
import com.theoriacodex.sources.http.HostOutageTracker
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer

internal class ScriptedMediaHost(
    @Volatile var bytes: ByteArray,
    @Volatile var etag: String? = VERSION,
    private val acceptsRanges: Boolean = true,
    private val protocol: Protocol = Protocol.HTTP_1_1,
    private val declaresLength: Boolean = true,
    private val bytesPerSecond: Long? = null,
) {
    val requests: MutableList<Request> = Collections.synchronizedList(mutableListOf())
    val cancelled = AtomicInteger()
    val throttledRanges = AtomicInteger()

    @Volatile var holdWholeAfter: Long = Long.MAX_VALUE

    @Volatile var holdRanges = false

    @Volatile var throttleRanges = false

    private val released = CountDownLatch(1)

    val outages = HostOutageTracker()

    val client: OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(recordingRateLimits(outages))
        .addInterceptor { chain -> serve(chain.request(), chain.call()) }
        .build()

    val ranges: List<String> get() = synchronized(requests) { requests.mapNotNull { it.header("Range") } }

    val wholeRequests: Int get() = synchronized(requests) { requests.count { it.header("Range") == null } }

    fun release() = released.countDown()

    private fun serve(request: Request, call: Call): Response {
        requests += request
        val range = request.header("Range")?.removePrefix("bytes=")?.split('-')?.map(String::toInt)
        if (range != null && throttleRanges) {
            throttledRanges.incrementAndGet()
            return response(request, call, HTTP_TOO_MANY_REQUESTS, ByteArray(0), hold = Long.MAX_VALUE)
        }
        val current = bytes
        val ifRange = request.header("If-Range")
        if (range == null || !acceptsRanges || ifRange != null && ifRange != etag) {
            return response(request, call, HTTP_OK, current, hold = holdWholeAfter)
        }
        val (start, end) = range
        val part = current.copyOfRange(start, end + 1)
        return response(request, call, HTTP_PARTIAL, part, if (holdRanges) 0 else Long.MAX_VALUE, "bytes $start-$end/${current.size}")
    }

    private fun response(request: Request, call: Call, code: Int, body: ByteArray, hold: Long, contentRange: String? = null) =
        Response.Builder()
            .request(request)
            .protocol(protocol)
            .code(code)
            .message("")
            .header("Content-Type", "image/gif")
            .apply { etag?.let { header("ETag", it) } }
            .apply { if (acceptsRanges) header("Accept-Ranges", "bytes") }
            .apply { contentRange?.let { header("Content-Range", it) } }
            .body(body(call, body, hold).asResponseBody("image/gif".toMediaType(), if (declaresLength) body.size.toLong() else -1))
            .build()

    private fun body(call: Call, body: ByteArray, hold: Long) = object : ForwardingSource(Buffer().write(body)) {
        private var position = 0L

        override fun read(sink: Buffer, byteCount: Long): Long {
            if (position >= hold) waitForRelease(call)
            val chunk = minOf(if (position < hold) minOf(byteCount, hold - position) else byteCount, PACE_BYTES)
            bytesPerSecond?.let { rate -> Thread.sleep(maxOf(1L, chunk * MILLIS_PER_SECOND / rate)) }
            if (call.isCanceled()) cancel()
            return super.read(sink, chunk).also { if (it > 0) position += it }
        }
    }.buffer()

    private fun waitForRelease(call: Call) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(HOLD_SECONDS)
        while (!released.await(POLL_MS, TimeUnit.MILLISECONDS)) {
            if (call.isCanceled()) cancel()
            check(System.nanoTime() < deadline) { "a held body was never released" }
        }
    }

    private fun cancel(): Nothing {
        cancelled.incrementAndGet()
        throw IOException("Canceled")
    }

    companion object {
        const val VERSION = "\"v1\""
        const val URL = "https://media.test/animation.gif"
        private const val HTTP_OK = 200
        private const val HTTP_PARTIAL = 206
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private const val POLL_MS = 5L
        private const val HOLD_SECONDS = 20L
        private const val PACE_BYTES = 16L * 1024
        private const val MILLIS_PER_SECOND = 1_000L
    }
}
