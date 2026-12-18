package com.theoriacodex.app.viewer

import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.sources.http.await
import com.theoriacodex.sources.http.isRateLimitHold
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Semaphore
import okhttp3.Headers.Companion.toHeaders
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.blackholeSink

internal class VideoConnectionWarmer(
    client: OkHttpClient,
    private val now: () -> Long = { System.nanoTime() / NANOS_PER_MILLI },
) {
    private val client = client.newBuilder().dispatcher(Dispatcher()).callTimeout(WARM_UP_TIMEOUT_MS, TimeUnit.MILLISECONDS).build()
    private val inFlight = Semaphore(MAX_WARM_UPS_IN_FLIGHT)
    private val warmedAt = ConcurrentHashMap<String, Long>()

    suspend fun warm(
        location: String,
        headers: Map<String, String>,
        transfer: VideoTransfers.Transfer? = null,
        rateLimited: Boolean = true,
    ): Boolean {
        val url = location.toHttpUrlOrNull() ?: return false
        if (!rateLimited) return runCatchingPreservingCancellation { exchange(url, headers, transfer) }.getOrDefault(false)
        val origin = url.origin()
        val at = now()
        if (warmedAt.size > WARMED_ORIGINS_KEPT) warmedAt.values.removeIf { last -> at - last >= WARM_UP_REPEAT_MS }
        var reserved = false
        warmedAt.compute(origin) { _, last ->
            if (last != null && at - last < WARM_UP_REPEAT_MS) last else at.also { reserved = true }
        }
        if (!reserved) return false
        if (!inFlight.tryAcquire()) {
            warmedAt.remove(origin, at)
            return false
        }
        var finished = false
        return try {
            val result = runCatchingPreservingCancellation { exchange(url, headers, transfer) }
            finished = result.exceptionOrNull().let { it !is RevokedVideoTransfer && it?.isRateLimitHold != true }
            result.getOrDefault(false)
        } finally {
            if (!finished) warmedAt.remove(origin, at)
            inFlight.release()
        }
    }

    private suspend fun exchange(url: HttpUrl, headers: Map<String, String>, transfer: VideoTransfers.Transfer?): Boolean {
        val request = Request.Builder().url(url).headers(headers.toHeaders()).header("Range", "bytes=0-0")
            .tag(VideoTransfers.Transfer::class.java, transfer).standingDownFor(transfer).build()
        val call = client.newCall(request)
        if (transfer?.attach(call) == false) throw CancellationException("Video warm-up revoked")
        return call.await { response ->
            val body = response.body
            val length = body.contentLength()
            val small = length in 0..WARM_UP_DRAIN_LIMIT_BYTES || length < 0 && !body.source().request(WARM_UP_DRAIN_LIMIT_BYTES + 1)
            if (small) body.source().readAll(blackholeSink()) else call.cancel()
            response.code != HTTP_TOO_MANY_REQUESTS
        }
    }

    private fun HttpUrl.origin() = "$scheme://$host:$port"
}

private const val MAX_WARM_UPS_IN_FLIGHT = 2
private const val HTTP_TOO_MANY_REQUESTS = 429
private const val WARM_UP_REPEAT_MS = 30_000L
private const val WARMED_ORIGINS_KEPT = 64
private const val WARM_UP_TIMEOUT_MS = 8_000L
private const val WARM_UP_DRAIN_LIMIT_BYTES = 64L * 1024L
private const val NANOS_PER_MILLI = 1_000_000L
