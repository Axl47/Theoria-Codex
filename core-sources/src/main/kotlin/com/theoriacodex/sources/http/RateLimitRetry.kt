package com.theoriacodex.sources.http

import com.theoriacodex.sources.common.sourceCall
import java.io.IOException
import okhttp3.OkHttpClient
import okhttp3.Request

class RateLimitRetry(private val tracker: HostOutageTracker, private val okHttpClient: OkHttpClient = defaultSourceOkHttpClient) {
    suspend fun retry(url: String): Unit = sourceCall {
        val host = HostOutageTracker.hostKey(url) ?: return@sourceCall
        val held = tracker.outages.value[host] ?: return@sourceCall
        try {
            okHttpClient.newCall(Request.Builder().url(url).build()).await { response ->
                val answered = response.request.url.toString()
                when (HostOutageTracker.outageKindOf(response.code, response.headers.toMultimap())) {
                    HostOutageKind.RATE_LIMITED -> tracker.recordResponse(answered, response.code, response.headers.toMultimap())
                    else -> tracker.lift(host, held)
                }
            }
        } catch (_: IOException) {
            return@sourceCall
        }
    }
}
