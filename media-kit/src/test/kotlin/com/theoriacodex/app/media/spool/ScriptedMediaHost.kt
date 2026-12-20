package com.theoriacodex.app.media.spool

import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.sources.http.HostOutageTracker
import com.theoriacodex.sources.http.RateLimitInterceptor
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlinx.coroutines.flow.first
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
import org.junit.Assume.assumeFalse

internal suspend fun MediaSpool.completeAfterRestart(host: ScriptedMediaHost, request: SpoolRequest, next: ByteArray): Triple<SpoolEntry, Long, Long> {
    host.holdWholeAfter = HELD_BEFORE_RESTART
    return open(request, AdmissionRole.NEXT_SWIPE) { lease ->
        val earlier = lease.views.first { it.contiguousPrefix >= HELD_BEFORE_RESTART }.transferId
        host.bytes = next
        host.etag = "\"v2\""
        lease.role = AdmissionRole.ACTIVE
        lease.views.first { it.transferId > earlier }
        host.release()
        lease.awaitComplete()
        Triple(lease.entry, earlier, lease.view.transferId)
    }
}

private const val HELD_BEFORE_RESTART = 64L * 1024

internal suspend fun <T> readOnly(directory: File, block: suspend () -> T): T = try {
    directory.setWritable(false)
    assumeFalse(directory.canWrite())
    block()
} finally {
    directory.setWritable(true)
}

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
    val openBodies = AtomicInteger()
    val closedBodies = AtomicInteger()
    val heldBodies = AtomicInteger()
    private val rangeArrivals = AtomicInteger()

    @Volatile var lastWholeByteAt = 0L

    @Volatile var holdWholeAfter: Long = Long.MAX_VALUE

    @Volatile var holdRanges = false

    @Volatile var throttleRanges = false

    @Volatile var throttleRange: (Int) -> Boolean = { false }

    @Volatile var failRanges = false

    @Volatile var ignoresIfRange = false

    @Volatile var lastModified: String? = null

    @Volatile var date: String? = null

    @Volatile var redirect: (Request, Int) -> Redirect? = { _, _ -> null }

    @Volatile var onRequest: (Request, Int) -> Unit = { _, _ -> }

    @Volatile var status: Int? = null

    @Volatile var statusFor: (Request) -> Int? = { null }

    @Volatile var truncateAt: Int? = null

    @Volatile var ignoresCancel = false

    @Volatile var stalls = 0

    @Volatile var stallAfter = 0L

    @Volatile var endDelayMs = 0L

    private val released = CountDownLatch(1)

    val outages = HostOutageTracker()

    val client: OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(RateLimitInterceptor(outages))
        .addInterceptor { chain -> serve(chain.request(), chain.call(), chain.readTimeoutMillis().toLong()) }
        .build()

    val ranges: List<String> get() = synchronized(requests) { requests.mapNotNull { it.header("Range") } }

    val wholeRequests: Int get() = synchronized(requests) { requests.count { it.header("Range") == null } }

    @Synchronized
    fun publish(next: ByteArray, tag: String) {
        bytes = next
        etag = tag
    }

    fun release() = released.countDown()

    private fun serve(request: Request, call: Call, readTimeoutMs: Long): Response {
        requests += request
        val rangeIndex = if (request.header("Range") != null) rangeArrivals.getAndIncrement() else -1
        onRequest(request, rangeIndex)
        val redirected = redirect(request, rangeIndex)
        val answered = redirected?.let { request.newBuilder().url(it.url).build() } ?: request
        val (published, tag) = synchronized(this) { bytes to etag }
        (statusFor(request) ?: status)?.let { code -> return response(answered, call, code, ByteArray(0), Pacing(), tag = tag) }
        val stall = synchronized(this) { (stalls > 0).also { if (it) stalls-- } }
        val pacing = if (stall) Pacing(stallAt = stallAfter, readTimeoutMs = readTimeoutMs) else Pacing()
        val range = request.header("Range")?.removePrefix("bytes=")?.split('-')?.map(String::toInt)
        if (range != null && failRanges) return response(answered, call, HTTP_UNAVAILABLE, ByteArray(0), pacing, tag = tag)
        if (range != null && (throttleRanges || throttleRange(rangeIndex))) {
            throttledRanges.incrementAndGet()
            return response(answered, call, HTTP_TOO_MANY_REQUESTS, ByteArray(0), pacing, tag = tag)
        }
        val current = redirected?.bytes ?: published
        val ifRange = request.header("If-Range")
        if (range == null || !acceptsRanges || ifRange != null && ifRange != (tag ?: lastModified) && !ignoresIfRange) {
            return response(answered, call, HTTP_OK, current, pacing.copy(holdAt = holdWholeAfter, whole = true), tag = tag)
        }
        val (start, end) = range
        val part = current.copyOfRange(start, end + 1)
        val held = pacing.copy(holdAt = if (holdRanges) 0 else Long.MAX_VALUE)
        return response(answered, call, HTTP_PARTIAL, part, held, "bytes $start-$end/${current.size}", tag)
    }

    private fun response(request: Request, call: Call, code: Int, body: ByteArray, pacing: Pacing, contentRange: String? = null, tag: String?) =
        Response.Builder()
            .request(request)
            .protocol(protocol)
            .code(code)
            .message("")
            .header("Content-Type", "image/gif")
            .apply { tag?.let { header("ETag", it) } }
            .apply { lastModified?.let { header("Last-Modified", it) } }
            .apply { date?.let { header("Date", it) } }
            .apply { if (acceptsRanges) header("Accept-Ranges", "bytes") }
            .apply { contentRange?.let { header("Content-Range", it) } }
            .body(sent(call, body, pacing).asResponseBody("image/gif".toMediaType(), if (declaresLength) body.size.toLong() else -1))
            .build()

    private fun sent(call: Call, body: ByteArray, pacing: Pacing) =
        body(call, truncateAt?.let { body.copyOf(minOf(it, body.size)) } ?: body, pacing)

    private fun body(call: Call, body: ByteArray, pacing: Pacing) = object : ForwardingSource(Buffer().write(body)) {
        private var position = 0L
        private var held = false
        private val closed = AtomicBoolean(false)

        init {
            openBodies.incrementAndGet()
        }

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                openBodies.decrementAndGet()
                closedBodies.incrementAndGet()
            }
            super.close()
        }

        override fun read(sink: Buffer, byteCount: Long): Long {
            if (position >= pacing.stallAt) stall(call, pacing.readTimeoutMs)
            if (position >= pacing.holdAt) {
                if (!held) heldBodies.incrementAndGet()
                held = true
                waitForRelease(call)
            }
            val until = minOf(pacing.holdAt, pacing.stallAt)
            val chunk = minOf(if (position < until) minOf(byteCount, until - position) else byteCount, PACE_BYTES)
            bytesPerSecond?.let { rate -> Thread.sleep(maxOf(1L, chunk * MILLIS_PER_SECOND / rate)) }
            if (call.isCanceled() && !ignoresCancel) cancel()
            return super.read(sink, chunk).also { read ->
                if (read < 0) Thread.sleep(endDelayMs)
                if (read > 0) position += read
                if (read > 0 && pacing.whole) lastWholeByteAt = System.nanoTime()
            }
        }
    }.buffer()

    private fun stall(call: Call, readTimeoutMs: Long): Nothing {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(readTimeoutMs)
        while (System.nanoTime() < deadline) {
            if (call.isCanceled()) cancel()
            Thread.sleep(POLL_MS)
        }
        throw SocketTimeoutException("timeout")
    }

    private fun waitForRelease(call: Call) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(HOLD_SECONDS)
        while (!released.await(POLL_MS, TimeUnit.MILLISECONDS)) {
            if (call.isCanceled() && !ignoresCancel) cancel()
            check(System.nanoTime() < deadline) { "a held body was never released" }
        }
    }

    private fun cancel(): Nothing {
        cancelled.incrementAndGet()
        throw IOException("Canceled")
    }

    class Redirect(val url: String, val bytes: ByteArray)

    private data class Pacing(val holdAt: Long = Long.MAX_VALUE, val stallAt: Long = Long.MAX_VALUE, val readTimeoutMs: Long = 0, val whole: Boolean = false)

    companion object {
        const val VERSION = "\"v1\""
        const val URL = "https://media.test/animation.gif"
        private const val HTTP_OK = 200
        private const val HTTP_PARTIAL = 206
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private const val HTTP_UNAVAILABLE = 503
        private const val POLL_MS = 5L
        private const val HOLD_SECONDS = 20L
        private const val PACE_BYTES = 16L * 1024
        private const val MILLIS_PER_SECOND = 1_000L
    }
}

internal fun gif(size: Int, seed: Int = size): ByteArray = Random(seed).nextBytes(size).also { "GIF89a".toByteArray().copyInto(it) }

internal fun MediaSpool.keptFile(key: String): File? = File(directory, key).takeIf(File::isFile)
