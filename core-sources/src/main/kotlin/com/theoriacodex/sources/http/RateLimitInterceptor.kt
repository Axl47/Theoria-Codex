package com.theoriacodex.sources.http

import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

class RateLimitInterceptor(
    private val outages: HostOutageTracker,
    private val standsDown: (Call) -> Boolean = { it.request().standsDown },
) : Interceptor {
    val beforeConnecting: Interceptor = BeforeConnecting()

    private inner class BeforeConnecting : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            if (standsDown(chain.call())) outages.ensureNotRateLimited(chain.request().url.toString())
            return chain.proceed(chain.request())
        }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val standing = standsDown(chain.call())
        if (standing) outages.ensureNotRateLimited(chain.request().url.toString())
        val response = chain.proceed(chain.request())
        if (response.code != HTTP_TOO_MANY_REQUESTS) return response
        val answered = response.request
        val url = answered.url.toString()
        val headers = response.headers.toMultimap()
        val recorded = answered.tag(NotRecorded::class.java) == null &&
            (standing || outages.isFirstRefusal(chain.call().request().url.toString()))
        if (recorded) outages.recordResponse(url, response.code, headers)
        if (!standing) return response
        response.close()
        throw HostUnavailableException(
            HostOutageTracker.hostKey(url).orEmpty(), HostOutageKind.RATE_LIMITED, headers.retryAfterMs(System.currentTimeMillis()),
        )
    }

    private object NotRecorded

    private object StandsDown

    companion object {
        private const val HTTP_TOO_MANY_REQUESTS = 429

        fun Request.Builder.withoutRateLimitRecording(): Request.Builder = tag(NotRecorded::class.java, NotRecorded)

        fun Request.Builder.standingDownWhileHeld(): Request.Builder = tag(StandsDown::class.java, StandsDown)

        val Request.standsDown: Boolean get() = tag(StandsDown::class.java) != null
    }
}

fun OkHttpClient.holdingRateLimits(outages: HostOutageTracker): OkHttpClient = newBuilder().holdingRateLimits(outages).build()

fun OkHttpClient.Builder.holdingRateLimits(outages: HostOutageTracker): OkHttpClient.Builder {
    val rateLimits = RateLimitInterceptor(outages) { true }
    return addInterceptor(rateLimits.beforeConnecting).addNetworkInterceptor(rateLimits)
}
