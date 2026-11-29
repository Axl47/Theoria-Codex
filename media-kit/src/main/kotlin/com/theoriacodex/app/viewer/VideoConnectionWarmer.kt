package com.theoriacodex.app.viewer

import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.sources.http.await
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.sync.Semaphore
import okhttp3.Headers.Companion.toHeaders
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.blackholeSink

internal class VideoConnectionWarmer(
    client: OkHttpClient,
    private val now: () -> Long = { System.nanoTime() / NANOS_PER_MILLI },
) {
    private val client = client.newBuilder().callTimeout(WARM_UP_TIMEOUT_MS, TimeUnit.MILLISECONDS).build()
    private val inFlight = Semaphore(MAX_WARM_UPS_IN_FLIGHT)
    private val warmedAt = ConcurrentHashMap<String, Long>()

    suspend fun warm(location: String, headers: Map<String, String>): Boolean {
        val url = location.toHttpUrlOrNull() ?: return false
        val origin = url.origin()
        val at = now()
        val last = warmedAt[origin]
        if (last != null && at - last < WARM_UP_REPEAT_MS) return false
        if (!inFlight.tryAcquire()) return false
        return try {
            warmedAt[origin] = at
            runCatchingPreservingCancellation { exchange(url, headers) }.isSuccess
        } finally {
            inFlight.release()
        }
    }

    private suspend fun exchange(url: HttpUrl, headers: Map<String, String>) {
        val request = Request.Builder().url(url).headers(headers.toHeaders()).header("Range", "bytes=0-0").build()
        val call = client.newCall(request)
        call.await { response ->
            if (response.body.contentLength() in 0..WARM_UP_DRAIN_LIMIT_BYTES) response.body.source().readAll(blackholeSink()) else call.cancel()
        }
    }

    private fun HttpUrl.origin() = "$scheme://$host:$port"
}

private const val MAX_WARM_UPS_IN_FLIGHT = 2
private const val WARM_UP_REPEAT_MS = 30_000L
private const val WARM_UP_TIMEOUT_MS = 8_000L
private const val WARM_UP_DRAIN_LIMIT_BYTES = 64L * 1024L
private const val NANOS_PER_MILLI = 1_000_000L
